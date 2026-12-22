"""D-064: export the who-is-who network (OSNet x0.25, trained to recognise people across security cameras) to LiteRT.

Recipe only: the exported file is committed under app/src/main/assets/models/ and pinned in models/manifest.json; a new
export has another hash. Weights and code are MIT licensed (https://github.com/KaiyangZhou/deep-person-reid,
https://huggingface.co/kaiyangzhou/osnet); the weights were trained on MSMT17, a research data set.

    pip install litert-torch==0.11.1 numpy            # brings torch and ai-edge-litert
    pip download --no-deps --no-binary :all: torchreid==0.2.5   # only osnet.py of it is used; unpack it
    python models/export_who.py --weights <osnet_x0_25_msmt17….pth> --osnet <torchreid-0.2.5/torchreid/reid/models/osnet.py> --out osnet_x0_25_msmt17.tflite

Input 1×256×128×3, RGB in 0..1; output 1×512 of length 1. The means and deviations of the training pictures are inside.
"""
import argparse
import hashlib
import importlib.util
from pathlib import Path

WEIGHTS_SHA256 = "cf55163d78fc44c62c82f85ab62d39f10438679b5abe8c698ae08cfa84aa6e18"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--weights", type=Path, required=True)
    ap.add_argument("--osnet", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    a = ap.parse_args()
    got = hashlib.sha256(a.weights.read_bytes()).hexdigest()
    if got != WEIGHTS_SHA256:
        raise SystemExit(f"weights sha256 {got} != {WEIGHTS_SHA256}")

    import litert_torch
    import numpy as np
    import torch
    from ai_edge_litert.interpreter import Interpreter

    spec = importlib.util.spec_from_file_location("osnet", a.osnet)
    osnet = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(osnet)
    state = torch.load(a.weights, map_location="cpu", weights_only=True)
    state = {k.replace("module.", ""): v for k, v in state.get("state_dict", state).items()}
    net = osnet.osnet_x0_25(num_classes=state["classifier.weight"].shape[0], pretrained=False)
    net.load_state_dict(state)
    net.eval()

    class Wrapper(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.net = net
            self.register_buffer("mean", torch.tensor([.485, .456, .406]).view(1, 3, 1, 1))
            self.register_buffer("std", torch.tensor([.229, .224, .225]).view(1, 3, 1, 1))

        def forward(self, x):
            v = self.net.fc(self.net.featuremaps((x.permute(0, 3, 1, 2) - self.mean) / self.std).mean((2, 3)))
            return v / torch.sqrt((v * v).sum(1, keepdim=True) + 1e-12)

    w = Wrapper().eval()
    x = torch.rand(1, 256, 128, 3)
    with torch.no_grad():
        want = w(x).numpy()
        plain = net((x.permute(0, 3, 1, 2) - w.mean) / w.std).numpy()
    assert np.abs(want - plain / np.linalg.norm(plain)).max() < 1e-4, "the wrapper is not the network"
    litert_torch.convert(w, (x,)).export(str(a.out))
    i = Interpreter(model_path=str(a.out))
    i.allocate_tensors()
    i.set_tensor(i.get_input_details()[0]["index"], x.numpy())
    i.invoke()
    print("cosine PyTorch / LiteRT", float((i.get_tensor(i.get_output_details()[0]["index"]) * want).sum()))
    print(a.out, a.out.stat().st_size, hashlib.sha256(a.out.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
