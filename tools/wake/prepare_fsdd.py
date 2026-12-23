"""Create reproducible replay trials from a local Free Spoken Digit Dataset v1.0.10 ZIP."""

import argparse
from pathlib import Path
from zipfile import ZipFile


def prepare(archive: Path, output: Path, speaker: str, digit: int) -> None:
    with ZipFile(archive) as dataset:
        entries = {Path(n).name: n for n in dataset.namelist() if "/recordings/" in n and n.endswith(".wav")}
        speakers = sorted({name.split("_")[1] for name in entries})
        if len(entries) != 3000 or len(speakers) != 6 or speaker not in speakers:
            raise ValueError(f"Check the dataset version and speaker. Found: {speakers}")

        # Require a new folder to prevent stale takes or private audio mixing into a run.
        output.mkdir(parents=True, exist_ok=False)

        def add(group: str, word: int, voice: str, indices: range) -> None:
            folder = output / group
            folder.mkdir(exist_ok=True)
            for i in indices:
                name = f"{word}_{voice}_{i}.wav"
                (folder / name).write_bytes(dataset.read(entries[name]))

        add("enroll", digit, speaker, range(10))
        add("positive", digit, speaker, range(10, 50))
        for other in speakers:
            if other != speaker:
                add("other-speaker", digit, other, range(10))
        for word in range(10):
            if word != digit:
                add("other-word", word, speaker, range(10))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("speaker", help="george, jackson, lucas, nicolas, theo or yweweler")
    parser.add_argument("digit", type=int, choices=range(10))
    args = parser.parse_args()
    prepare(args.archive, args.output, args.speaker, args.digit)
