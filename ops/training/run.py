import glob
import os
import random
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

subprocess.run([sys.executable, "-m", "pip", "install", "-q", "-U", "ultralytics", "fiftyone", "tensorflow==2.19.0", "onnx2tf", "tf_keras"], check=False)

import fiftyone as fo
import fiftyone.zoo as foz
import fiftyone.utils.openimages as fouo
from ultralytics import YOLO

WORK = Path("/kaggle/working")
DS = Path("/kaggle/temp/opensight_ds")
PER_CLASS = int(os.environ.get("PER_CLASS", "2000"))
EPOCHS = int(os.environ.get("EPOCHS", "80"))

NAMES = ["person", "motorcycle", "bicycle", "car", "bus", "truck", "animal", "pole", "pothole", "door", "stairs", "bench", "traffic light"]
OI_MAP = {
    "Person": "person", "Man": "person", "Woman": "person", "Boy": "person", "Girl": "person",
    "Motorcycle": "motorcycle", "Bicycle": "bicycle",
    "Car": "car", "Taxi": "car", "Van": "car", "Bus": "bus", "Truck": "truck",
    "Dog": "animal", "Cat": "animal", "Cattle": "animal", "Horse": "animal", "Goat": "animal",
    "Street light": "pole", "Door": "door", "Stairs": "stairs", "Bench": "bench", "Traffic light": "traffic light",
}

for split in ("train", "val"):
    (DS / "images" / split).mkdir(parents=True, exist_ok=True)
    (DS / "labels" / split).mkdir(parents=True, exist_ok=True)

available = set(fouo.get_classes())
oi_classes = [c for c in OI_MAP if c in available]
print("Open Images classes used:", oi_classes, flush=True)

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


for oi_split, split in (("train", "train"), ("validation", "val")):
    n = PER_CLASS * len(oi_classes) if split == "train" else 300 * len(oi_classes)
    ds = foz.load_zoo_dataset(
        "open-images-v7", split=oi_split, label_types=["detections"], classes=oi_classes,
        max_samples=n, shuffle=True, seed=7, dataset_name=f"oi_{oi_split}", only_matching=True,
    )
    for sample in ds:
        dets = sample["ground_truth"].detections if sample["ground_truth"] else []
        rows = []
        for d in dets:
            name = OI_MAP.get(d.label)
            if name is None:
                continue
            x, y, w, h = d.bounding_box
            rows.append(f"{NAMES.index(name)} {x + w / 2:.6f} {y + h / 2:.6f} {w:.6f} {h:.6f}")
        put(sample.filepath, rows, split)
    ds.delete()
    print("done", oi_split, counter, flush=True)

pothole_xml = glob.glob("/kaggle/input/**/annotations/*.xml", recursive=True)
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

yaml_path = DS / "data.yaml"
yaml_path.write_text(f"path: {DS}\ntrain: images/train\nval: images/val\nnames:\n" + "".join(f"  {i}: {n}\n" for i, n in enumerate(NAMES)))

model = YOLO("yolo26n.pt")
model.train(data=str(yaml_path), epochs=EPOCHS, imgsz=640, batch=64, device=[0, 1], workers=4,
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
