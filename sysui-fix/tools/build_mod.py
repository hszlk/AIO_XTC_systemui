from argparse import ArgumentParser
from pathlib import Path
from repack_v159 import package

def main(argv=None):
    root = Path(__file__).resolve().parents[1]
    workspace = root.parent
    parser = ArgumentParser(description="Package a versioned XTCSystemUI release")
    parser.add_argument("--version", type=int, default=176)
    parser.add_argument("--systemui", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--expected-systemui-sha256")
    args = parser.parse_args(argv)
    package(
        workspace / "inputs/module-template-v157.zip",
        args.systemui or workspace / f"outputs/XTCSystemUI-v{args.version}.apk",
        args.output or workspace / f"outputs/XTCSystemUI-v{args.version}.zip",
        args.version,
        args.expected_systemui_sha256,
    )


if __name__ == "__main__":
    main()
