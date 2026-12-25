"""Checks the wake phrase against synthetic voices, using the app's model, word list and default strictness."""
import json, re, subprocess, sys
from pathlib import Path
from vosk import KaldiRecognizer, Model, SetLogLevel

SRC = Path(__file__).parent.parent / "app/src/main/java/app/wakeword/local"
settings = (SRC / "Settings.java").read_text()
service = (SRC / "WakeService.java").read_text()
PHRASES = re.search(r'DEFAULT_PHRASES = "(.*?)"', settings).group(1).split(", ")
MIN = int(re.search(r'"confidence", (\d+)', settings).group(1)) / 100
DECOYS = re.findall(r'"(.*?)"', re.search(r"DECOYS = \{(.*?)\}", service, re.S).group(1))
YES = ["Hey Claude", "Hey Claude. What is the weather today?"]
NO = ["Hey there, how are you doing", "The cloud is moving over the hill", "Hey, close the door please",
      "I told Claude about it yesterday", "Okay, let us start the meeting now", "Hey Google, set a timer"]
VOICES = ["en-us", "en-gb", "en-us+f3", "en-gb+f2"]

SetLogLevel(0)  # prints a warning for any phrase word the model does not know
model = Model(sys.argv[1])
SetLogLevel(-1)

def heard(text, voice):
    subprocess.run(["espeak-ng", "-v", voice, "-s", "150", "-w", "/tmp/a.wav", text], check=True)
    pcm = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", "/tmp/a.wav", "-af", "adelay=700,apad=pad_dur=1",
                          "-ar", "16000", "-ac", "1", "-f", "s16le", "-"], check=True, capture_output=True).stdout
    rec = KaldiRecognizer(model, 16000, json.dumps(PHRASES + [d for d in DECOYS if d not in PHRASES]))
    rec.SetWords(True)
    words = []
    for i in range(0, len(pcm), 6400):
        if rec.AcceptWaveform(pcm[i:i + 6400]):
            words.append(json.loads(rec.Result()).get("result", []))
    words.append(json.loads(rec.FinalResult()).get("result", []))
    for part in words:
        for phrase in PHRASES:
            want = phrase.split()
            for i in range(len(part) - len(want) + 1):
                got = part[i:i + len(want)]
                if [w["word"] for w in got] == want and sum(w["conf"] for w in got) / len(want) >= MIN:
                    return True
    return False

hits = sum(heard(t, v) for t in YES for v in VOICES)
false_starts = [(t, v) for t in NO for v in VOICES if heard(t, v)]
print(f"Wake phrase heard: {hits} of {len(YES) * len(VOICES)}")
print(f"False starts: {len(false_starts)} of {len(NO) * len(VOICES)} {false_starts}")
sys.exit(0 if hits else 1)
