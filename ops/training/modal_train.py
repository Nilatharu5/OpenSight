import os
import subprocess
import threading
import time

import modal

HERE = os.path.dirname(os.path.abspath(__file__))
app = modal.App("opensight-train")
vol = modal.Volume.from_name("opensight-train", create_if_missing=True)
image = (
    modal.Image.debian_slim(python_version="3.12")
    .apt_install("libgl1", "libglib2.0-0")
    .pip_install("ultralytics", "tensorflow==2.19.0", "tf_keras", "onnx2tf", "onnx", "onnxslim", "sng4onnx", "onnx_graphsurgeon", "ai-edge-litert")
)


@app.function(image=image, gpu="T4", cpu=8, memory=24576, timeout=86400, volumes={"/vol": vol})
def train(code: str):
    with open("/tmp/run.py", "w") as fh:
        fh.write(code)
    env = dict(os.environ, NO_PIP="1", WORK_DIR="/vol/out", TMP_DIR="/tmp/work", INPUT_DIR="/vol/input", DEVICES="0")
    env["DS_DIR"] = "/vol/ds"
    proc = subprocess.Popen(["python", "/tmp/run.py"], env=env)
    stop = threading.Event()

    def saver():
        while not stop.wait(300):
            try:
                vol.commit()
            except Exception as error:
                print("commit failed", error, flush=True)

    thread = threading.Thread(target=saver, daemon=True)
    thread.start()
    result = proc.wait()
    stop.set()
    vol.commit()
    if result != 0:
        raise SystemExit(result)


@app.local_entrypoint()
def main():
    with open(os.path.join(HERE, "run.py")) as fh:
        train.remote(fh.read())
