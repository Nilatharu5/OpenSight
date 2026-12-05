import os
import subprocess

import modal

HERE = os.path.dirname(os.path.abspath(__file__))
app = modal.App("opensight-train")
vol = modal.Volume.from_name("opensight-train", create_if_missing=True)
image = (
    modal.Image.debian_slim(python_version="3.12")
    .apt_install("libgl1", "libglib2.0-0")
    .pip_install("ultralytics", "tensorflow==2.19.0", "tf_keras", "onnx2tf", "onnx", "onnxslim", "sng4onnx", "onnx_graphsurgeon", "ai-edge-litert")
    .add_local_file(os.path.join(HERE, "run.py"), "/root/run.py")
)


@app.function(gpu="T4", cpu=8, memory=24576, timeout=86400, volumes={"/vol": vol})
def train():
    env = dict(os.environ, NO_PIP="1", WORK_DIR="/vol/out", TMP_DIR="/tmp/work", INPUT_DIR="/vol/input", DEVICES="0")
    code = subprocess.run(["python", "/root/run.py"], env=env).returncode
    vol.commit()
    if code != 0:
        raise SystemExit(code)


@app.local_entrypoint()
def main():
    train.remote()
