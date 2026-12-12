from build_mod import main

if __name__ == "__main__":
    # Keep this historical entry point on v159 unless explicitly overridden.
    import sys
    main(["--version", "159", *sys.argv[1:]])
