import sys
import zipfile


def main():
    base, dex, out = sys.argv[1:4]
    with open(dex, "rb") as f:
        dexdata = f.read()
    if dexdata[:2] == b"PK":
        with zipfile.ZipFile(dex) as dz:
            dexdata = dz.read("classes.dex")
    with zipfile.ZipFile(base) as src, zipfile.ZipFile(out, "w") as z:
        for info in src.infolist():
            z.writestr(info, src.read(info.filename))
        zi = zipfile.ZipInfo("classes.dex", date_time=(2026, 1, 1, 0, 0, 0))
        zi.compress_type = zipfile.ZIP_DEFLATED
        z.writestr(zi, dexdata)
    print("unsigned apk entries ok, classes.dex bytes:", len(dexdata))


if __name__ == "__main__":
    main()
