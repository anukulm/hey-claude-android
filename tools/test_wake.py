"""Checks the wake phrase against synthetic voices, using the app's model, word list and default strictness."""
import json, re, subprocess, sys
from pathlib import Path
from vosk import KaldiRecognizer, Model, SetLogLevel, SpkModel

SRC = Path(__file__).parent.parent / "app/src/main/java/app/wakeword/local"
settings = (SRC / "Settings.java").read_text()
service = (SRC / "WakeService.java").read_text()
PHRASES = re.search(r'DEFAULT_PHRASES = "(.*?)"', settings).group(1).split(", ")
MIN = int(re.search(r'"confidence", (\d+)', settings).group(1)) / 100
DECOYS = re.findall(r'"(.*?)"', re.search(r"DECOYS = \{(.*?)\}", service, re.S).group(1))
YES = ["Hey Claude", "Hey Claude. What is the weather today?"]
NO = ["Hey there, how are you doing", "The cloud is moving over the hill", "Hey, close the door please",
      "I told Claude about it yesterday", "Okay, let us start the meeting now", "Hey Google, set a timer",
      "Hey, clothes are on the chair", "They closed the shop early", "Hey, clean the table please"]
VOICES = ["en-us", "en-gb", "en-us+f3", "en-gb+f2"]

def report(line):
    print(f"::notice::{line}")  # shown on the build summary page

SetLogLevel(0)  # prints a warning for any phrase word the model does not know
model = Model(sys.argv[1])
SetLogLevel(-1)
spk_model = SpkModel(sys.argv[2])

def results(text, voice, speed=150):
    subprocess.run(["espeak-ng", "-v", voice, "-s", str(speed), "-w", "/tmp/a.wav", text], check=True)
    pcm = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", "/tmp/a.wav", "-af", "adelay=700,apad=pad_dur=1",
                          "-ar", "16000", "-ac", "1", "-f", "s16le", "-"], check=True, capture_output=True).stdout
    rec = KaldiRecognizer(model, 16000, json.dumps(PHRASES + [d for d in DECOYS if d not in PHRASES]))
    rec.SetWords(True)
    rec.SetSpkModel(spk_model)
    parts = []
    for i in range(0, len(pcm), 6400):
        if rec.AcceptWaveform(pcm[i:i + 6400]):
            parts.append(json.loads(rec.Result()))
    return parts + [json.loads(rec.FinalResult())]

def heard(text, voice):
    for part in (r.get("result", []) for r in results(text, voice)):
        for phrase in PHRASES:
            want = phrase.split()
            for i in range(len(part) - len(want) + 1):
                got = part[i:i + len(want)]
                if [w["word"] for w in got] == want and sum(w["conf"] for w in got) / len(want) >= MIN:
                    return True
    return False

hits = sum(heard(t, v) for t in YES for v in VOICES)
false_starts = [(t, v) for t in NO for v in VOICES if heard(t, v)]
report(f"Wake phrase heard: {hits} of {len(YES) * len(VOICES)}")
report(f"False starts: {len(false_starts)} of {len(NO) * len(VOICES)} {false_starts}")

# Synthetic voices are only a rough stand-in for real people, so this part is a report, not a pass mark.
def voiceprint(voice, speed):
    for r in results("Hey Claude", voice, speed):
        if "spk" in r:
            size = sum(x * x for x in r["spk"]) ** 0.5
            return [x / size for x in r["spk"]]
    return None

prints = {(v, s): voiceprint(v, s) for v in VOICES for s in (120, 135, 150, 165)}
report(f"Long enough to check the voice: {sum(p is not None for p in prints.values())} of {len(prints)}")
known = [(k[0], p) for k, p in prints.items() if p]
same, different = [], []
for i, (va, a) in enumerate(known):
    for vb, b in known[i + 1:]:
        (same if va == vb else different).append(sum(x * y for x, y in zip(a, b)))
for name, scores in (("Same voice", same), ("Different voices", different)):
    if scores:
        report(f"{name}: similarity {min(scores):.2f} to {max(scores):.2f}, average {sum(scores) / len(scores):.2f}")
sys.exit(0 if hits else 1)
