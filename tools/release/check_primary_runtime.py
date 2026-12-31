"""Fail closed before publishing a release with an inactive stock authority."""
import pathlib
import re
import sys

REQUIRED = {
    ("boolean", "DEBUG"): "false",
    ("String", "APPLICATION_ID"): '"com.nadim.bikepart"',
    ("String", "BUILD_TYPE"): '"release"',
    ("boolean", "CONNECTED_STAGING"): "false",
    ("boolean", "PRIMARY_CHECKOUT_RUNTIME"): "true",
}


def verify(config: pathlib.Path):
    """Only an unambiguous generated Production build with primary runtime on passes.

    This checks the build configuration, not hosted backend or physical readiness.
    """
    source = config.read_text(encoding="utf-8")
    for (kind, field), expected in REQUIRED.items():
        values = re.findall(
            r"^[ \t]*public static final " + kind + r" " + field + r"[ \t]*=[ \t]*(.*?);[ \t]*$",
            source, re.MULTILINE,
        )
        if values != [expected]:
            raise ValueError(f"{field} must be {expected} in the generated release BuildConfig")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("expected the generated release BuildConfig.java")
        verify(pathlib.Path(sys.argv[1]))
    except (OSError, UnicodeError, ValueError) as error:
        # Do not print the generated file contents or local paths.
        reason = str(error) if isinstance(error, ValueError) and not isinstance(error, UnicodeError) else "release BuildConfig unreadable"
        sys.exit(f"Production publication blocked: {reason}")
    print("Production primary checkout build gate passed")
