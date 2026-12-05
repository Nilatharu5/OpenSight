import glob
import os
import random
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

if not os.environ.get("NO_PIP"):
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "-U", "ultralytics"], check=True)

import csv
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from ultralytics import YOLO

WORK = Path(os.environ.get("WORK_DIR", "/kaggle/working"))
TMP = Path(os.environ.get("TMP_DIR", "/kaggle/temp"))
WORK.mkdir(parents=True, exist_ok=True)
TMP.mkdir(parents=True, exist_ok=True)
INPUT = os.environ.get("INPUT_DIR", "/kaggle/input")
DEVICE = [int(x) for x in os.environ.get("DEVICES", "0,1").split(",")]
DS = Path(os.environ.get("DS_DIR", str(TMP / "opensight_ds")))
READY = DS / "ready"
PER_CLASS = int(os.environ.get("PER_CLASS", "2000"))
EPOCHS = int(os.environ.get("EPOCHS", "80"))
OI = "https://storage.googleapis.com/openimages"
IMG = "https://open-images-dataset.s3.amazonaws.com"

NAMES = ["person", "motorcycle", "bicycle", "car", "bus", "truck", "animal", "pole", "pothole", "door", "stairs", "bench", "traffic light"]
OI_MAP = {
    "Person": "person", "Man": "person", "Woman": "person", "Boy": "person", "Girl": "person",
    "Motorcycle": "motorcycle", "Bicycle": "bicycle",
    "Car": "car", "Taxi": "car", "Van": "car", "Bus": "bus", "Truck": "truck",
    "Dog": "animal", "Cat": "animal", "Cattle": "animal", "Horse": "animal", "Goat": "animal",
    "Street light": "pole", "Door": "door", "Stairs": "stairs", "Bench": "bench", "Traffic light": "traffic light",
}

def prepare():
    global counter
    shutil.rmtree(DS, ignore_errors=True)
    for split in ("train", "val"):
        (DS / "images" / split).mkdir(parents=True, exist_ok=True)
        (DS / "labels" / split).mkdir(parents=True, exist_ok=True)


    def fetch(url, dest):
        if not dest.exists():
            for attempt in range(3):
                try:
                    urllib.request.urlretrieve(url, dest)
                    return True
                except Exception as error:
                    print("retry", url, error, flush=True)
            return False
        return True


    fetch(f"{OI}/v7/oidv7-class-descriptions-boxable.csv", TMP / "classes.csv")
    mid_to_name = {}
    with open(TMP / "classes.csv") as fh:
        for row in csv.reader(fh):
            if len(row) >= 2 and row[1] in OI_MAP:
                mid_to_name[row[0]] = OI_MAP[row[1]]
    print("Open Images classes found:", len(mid_to_name), sorted(set(mid_to_name.values())), flush=True)

    counter = 0


    def put(img_path, rows, split):
        global counter
        if not rows:
            return
        counter += 1
        stem = f"img{counter:07d}"
        ext = Path(img_path).suffix.lower() or ".jpg"
        shutil.copy(img_path, DS / "images" / split / (stem + ext))
        (DS / "labels" / split / (stem + ".txt")).write_text("\n".join(rows) + "\n")


    SOURCES = {
        "train": (f"{OI}/v6/oidv6-train-annotations-bbox.csv", "train", PER_CLASS),
        "val": (f"{OI}/v5/validation-annotations-bbox.csv", "validation", max(150, PER_CLASS // 10)),
    }
    for split, (url, folder, per_class) in SOURCES.items():
        ann = TMP / f"{split}_bbox.csv"
        fetch(url, ann)
        boxes = {}
        with open(ann) as fh:
            reader = csv.DictReader(fh)
            for r in reader:
                name = mid_to_name.get(r["LabelName"])
                if name is None or r.get("IsGroupOf") == "1":
                    continue
                boxes.setdefault(r["ImageID"], []).append((name, float(r["XMin"]), float(r["XMax"]), float(r["YMin"]), float(r["YMax"])))
        ann.unlink()
        random.seed(7)
        ids = list(boxes)
        random.shuffle(ids)
        taken = {n: 0 for n in NAMES}
        chosen = []
        for image_id in ids:
            present = {b[0] for b in boxes[image_id]}
            if any(taken[n] < per_class for n in present):
                chosen.append(image_id)
                for n in present:
                    taken[n] += 1
        print(split, "images chosen", len(chosen), taken, flush=True)
        raw = TMP / f"raw_{split}"
        raw.mkdir(exist_ok=True)

        def grab(image_id):
            dest = raw / f"{image_id}.jpg"
            return image_id if fetch(f"{IMG}/{folder}/{image_id}.jpg", dest) else None

        with ThreadPoolExecutor(32) as pool:
            for image_id in pool.map(grab, chosen):
                if image_id is None:
                    continue
                rows = []
                for name, x1, x2, y1, y2 in boxes[image_id]:
                    rows.append(f"{NAMES.index(name)} {(x1 + x2) / 2:.6f} {(y1 + y2) / 2:.6f} {x2 - x1:.6f} {y2 - y1:.6f}")
                put(raw / f"{image_id}.jpg", rows, split)
                (raw / f"{image_id}.jpg").unlink()
        print("done", split, counter, flush=True)

    pothole_xml = glob.glob(INPUT + "/**/annotations/*.xml", recursive=True)
    random.seed(7)
    random.shuffle(pothole_xml)
    for i, xml_file in enumerate(pothole_xml):
        root = ET.parse(xml_file).getroot()
        fname = root.findtext("filename")
        img = glob.glob(str(Path(xml_file).parent.parent / "images" / fname))
        if not img:
            continue
        W = float(root.findtext("size/width"))
        H = float(root.findtext("size/height"))
        rows = []
        for obj in root.findall("object"):
            b = obj.find("bndbox")
            x1, y1, x2, y2 = (float(b.findtext(k)) for k in ("xmin", "ymin", "xmax", "ymax"))
            rows.append(f"{NAMES.index('pothole')} {(x1 + x2) / 2 / W:.6f} {(y1 + y2) / 2 / H:.6f} {(x2 - x1) / W:.6f} {(y2 - y1) / H:.6f}")
        put(img[0], rows, "val" if i % 10 == 0 else "train")
    print("pothole files", len(pothole_xml), "total images", counter, flush=True)



if not READY.exists():
    prepare()
    READY.write_text("ok")
else:
    print("dataset already prepared", flush=True)

yaml_path = DS / "data.yaml"
yaml_path.write_text(f"path: {DS}\ntrain: images/train\nval: images/val\nnames:\n" + "".join(f"  {i}: {n}\n" for i, n in enumerate(NAMES)))

last = WORK / "runs/opensight/weights/last.pt"
if last.exists():
    print("resuming from", last, flush=True)
    YOLO(str(last)).train(resume=True)
else:
    YOLO("yolo26n.pt").train(data=str(yaml_path), epochs=EPOCHS, imgsz=640, batch=64, device=DEVICE if len(DEVICE) > 1 else DEVICE[0], workers=4,
            project=str(WORK / "runs"), name="opensight", exist_ok=True, patience=20, cos_lr=True, close_mosaic=10)

best = WORK / "runs/opensight/weights/best.pt"
final = YOLO(str(best))
metrics = final.val(data=str(yaml_path), imgsz=640, device=0)
(WORK / "metrics.txt").write_text(str(metrics.results_dict) + "\n")
out = final.export(format="tflite", imgsz=320, int8=True, data=str(yaml_path))
for f in glob.glob(str(WORK / "runs/opensight/weights/**/*.tflite"), recursive=True):
    shutil.copy(f, WORK / Path(f).name)
shutil.copy(best, WORK / "opensight_yolo26n_best.pt")
(WORK / "labels.txt").write_text("\n".join(NAMES) + "\n")
print("EXPORTED", out, flush=True)
