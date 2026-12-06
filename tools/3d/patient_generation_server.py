"""Laptop worker for the Android demo. Connect the phone with adb reverse."""

import argparse
from hashlib import sha256
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from io import BytesIO
import json
import os
from pathlib import Path
from queue import Empty, Queue
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Lock, Thread
import time
from urllib.parse import urlsplit
from uuid import UUID, uuid4

from PIL import Image, ImageOps
import requests


SCRIPTS = Path(__file__).resolve().parent
ANGLES = ("left", "right", "front", "back")
STAGES = (
    "Preparing generation request",
    "Generating 3D body model",
    "Converting and optimizing model",
    "Creating static preview",
    "Saving patient model",
)
LOCK = Lock()
ACTIVE = set()
MAX_PHOTO = 10 * 1024 * 1024


class WorkflowError(Exception):
    pass


def atomic(path, data):
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_bytes(data)
    temporary.replace(path)


def update(work, **fields):
    work["state"].update(fields)
    atomic(work["case"] / "workflow.json", json.dumps(work["state"]).encode())


def stage(work, index, status):
    stages = work["state"]["stages"].copy()
    stages[index] = status
    update(work, stages=stages)


def studio(tool, arguments, timeout=90):
    """Call one MCP tool without starting a Codex model turn."""
    environment = None
    if "BRIA_API_TOKEN" in os.environ:
        environment = {key: value for key, value in os.environ.items() if key != "BRIA_API_TOKEN"}
    with subprocess.Popen(
        [CONFIG.codex, "app-server"], env=environment, stdin=subprocess.PIPE,
        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding="utf-8",
    ) as process:
        messages = Queue()

        def receive():
            try:
                for line in process.stdout:
                    messages.put(json.loads(line))
            finally:
                messages.put(None)

        Thread(target=receive, daemon=True).start()
        deadline = time.monotonic() + timeout

        def send(message):
            process.stdin.write(json.dumps(message) + "\n")
            process.stdin.flush()

        def call(request_id, method, params):
            send({"id": request_id, "method": method, "params": params})
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise WorkflowError("The Studio MCP request timed out.")
                try:
                    reply = messages.get(timeout=remaining)
                except Empty:
                    raise WorkflowError("The Studio MCP request timed out.") from None
                if reply is None:
                    raise WorkflowError("The local Codex MCP transport closed unexpectedly.")
                if reply.get("id") != request_id:
                    continue
                if "error" in reply:
                    raise WorkflowError(f"Studio MCP transport rejected {method}.")
                return reply["result"]

        try:
            call(1, "initialize", {
                "clientInfo": {"name": "vetterment_worker", "version": "1.0"},
                "capabilities": {"experimentalApi": True},
            })
            send({"method": "initialized"})
            thread = call(2, "thread/start", {
                "ephemeral": True, "sandbox": "read-only", "approvalPolicy": "never",
            })["thread"]["id"]
            result = call(3, "mcpServer/tool/call", {
                "threadId": thread, "server": "tripo", "tool": tool, "arguments": arguments,
            })
        finally:
            if process.poll() is None:
                process.terminate()
        if result.get("isError"):
            raise WorkflowError(f"Tripo Studio rejected {tool}.")
        return result.get("structuredContent") or json.loads(result["content"][0]["text"])


def checked_url(url):
    parts = urlsplit(url)
    if parts.scheme != "https" or not parts.hostname or parts.username or parts.password:
        raise WorkflowError("Tripo did not return a valid HTTPS file link.")
    return url


def download_studio_model(model_id, directory):
    asset = studio("tripo_get_model_asset", {"model_id": model_id})["model"]
    if not asset.get("model_url"):
        raise WorkflowError("The Studio asset did not provide a model download.")
    temporary = directory / "tripo.tmp"
    try:
        with requests.get(checked_url(asset["model_url"]), stream=True, timeout=120, allow_redirects=False) as response:
            if response.status_code != 200:
                raise WorkflowError(f"Tripo model download returned HTTP {response.status_code}.")
            with temporary.open("wb") as output:
                for chunk in response.iter_content(1024 * 1024):
                    output.write(chunk)
                    if output.tell() > 150 * 1024 * 1024:
                        raise WorkflowError("Tripo returned a model larger than the laptop limit.")
        with temporary.open("rb") as source:
            header = source.read(27)
        size = temporary.stat().st_size
        if header.startswith(b"glTF") and int.from_bytes(header[4:8], "little") == 2 and int.from_bytes(header[8:12], "little") == size:
            suffix = "glb"
        elif header.startswith(b"Kaydara FBX Binary  \x00\x1a\x00") and size > len(header):
            suffix = "fbx"
        else:
            raise WorkflowError("Tripo did not return a supported GLB or binary FBX.")
        destination = directory / f"tripo.{suffix}"
        temporary.replace(destination)
        return destination
    finally:
        temporary.unlink(missing_ok=True)


def check_studio_delivery():
    models = studio("tripo_list_model_assets", {"page_size": 1})["models"]
    if not models:
        raise WorkflowError("Studio has no existing model to verify unattended downloads.")
    with TemporaryDirectory(dir=CONFIG.data) as directory:
        download_studio_model(models[0]["model_id"], Path(directory))
    return len(models)


def backend(work, method, path, **kwargs):
    headers = kwargs.pop("headers", {})
    return requests.request(
        method, CONFIG.supabase + path,
        headers={"apikey": CONFIG.publishable_key, "Authorization": work["authorization"], **headers},
        timeout=60, allow_redirects=False, **kwargs,
    )


def check_rollout(work):
    result = backend(work, "POST", "/rest/v1/rpc/register_patient_body_model",
                     json={"p_case_id": work["id"], "p_object_path": None})
    if result.status_code == 400:
        for reason in ("Only the veterinarian who claimed this case can change its 3D model",
                       "3D models are only available for Confinement and Surgery cases",
                       "This account is deactivated", "Veterinarian access required"):
            if reason in result.text:
                raise WorkflowError(reason + ".")
    if result.status_code != 400 or "Model file is missing or belongs to another pet" not in result.text:
        raise WorkflowError("Model review storage is unavailable. Apply the approved Supabase rollout first.")


def attach_to_case(work, path=None, model_id=None):
    # Finished models are linked to the case straight away; there is no separate apply step.
    payload = {"p_case_id": work["id"], "p_object_path": path, "p_model_id": model_id}
    response = backend(work, "POST", "/rest/v1/rpc/save_case_visualization", json=payload)
    response.raise_for_status()
    return str(UUID(response.json()))


def prepare(work):
    state, directory = work["state"], work["case"]
    source = directory / (state["photo"] + ".jpg")
    output = directory / (state["photo"] + ".png")
    if not output.is_file():
        temporary = directory / "prepared-in-progress.png"
        temporary.unlink(missing_ok=True)
        command = [sys.executable, "-u", str(SCRIPTS / "prepare_body_photo.py"),
                   str(source), str(temporary), "--edited-cache",
                   str(directory / (state["photo"] + ".edited"))]
        if CONFIG.bria_env:
            command.extend(["--env-file", CONFIG.bria_env])
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              text=True, encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                if line.startswith("Removing the background"):
                    with LOCK:
                        update(work, preparation="Removing the background…")
            if process.wait() or not temporary.is_file():
                if (directory / (state["photo"] + ".bria-pending")).is_file():
                    raise WorkflowError("The original Bria edit was not confirmed. The laptop did not send another edit.")
                raise WorkflowError("Photo preparation failed. Check the Bria configuration and retry.")
        with Image.open(temporary) as image:
            image.verify()
        temporary.replace(output)
    with LOCK:
        update(work, phase="prepared", preparation="")


def studio_task_id(result):
    task = result.get("task", result)
    value = task.get("task_id")
    if not isinstance(value, str) or not value.strip() or result.get("admission_unconfirmed") or task.get("admission_unconfirmed"):
        raise WorkflowError("Tripo has not confirmed the original task. Retry only checks the same request.")
    return value


def generate(work):
    state = work["state"]
    directory = work["case"] / state["job"]
    directory.mkdir(exist_ok=True)
    raw = next((path for path in (directory / "tripo.glb", directory / "tripo.fbx") if path.is_file()), None)
    converted = directory / "body.glb"
    preview = directory / "preview.png"
    active_stage = 0

    def mark(index, status):
        nonlocal active_stage
        active_stage = index
        with LOCK:
            stage(work, index, status)

    try:
        mark(0, "Processing")
        if raw is None and not state.get("task_id") and not state.get("submitted"):
            image = (directory / "approved.png").read_bytes()
            if sha256(image).hexdigest() != state["approved"]:
                raise WorkflowError("The approved photo changed. Start with the current saved photo.")
            grant = studio("tripo_create_image_upload_grant",
                           {"content_type": "image/png", "size_bytes": len(image)})
            grant = grant.get("upload_grant", grant)
            response = requests.put(checked_url(grant["upload_url"]), data=image,
                                    headers=grant["required_headers"] or {}, timeout=120, allow_redirects=False)
            if not response.ok or response.is_redirect:
                raise WorkflowError("Tripo did not accept the prepared photograph.")
            with LOCK:
                update(work, image_key=grant["object_key"])
        mark(0, "Completed")
        mark(1, "Processing")
        if raw is None:
            if not state.get("task_id"):
                if state.get("submitted"):
                    result = studio("tripo_get_model_task_by_idempotency_key", {
                        "creation_tool": "tripo_image_to_model", "idempotency_key": state["job"],
                    })
                    if result.get("found") is False:
                        raise WorkflowError("Studio did not find the original request. Acceptance and charging remain unconfirmed.")
                else:
                    with LOCK:
                        update(work, submitted=True)
                    result = studio("tripo_image_to_model", {
                        "image_key": state["image_key"], "family": "hd", "model_version": "v3.1-20260211",
                        "texture": False, "idempotency_key": state["job"],
                    })
                task = studio_task_id(result)
                with LOCK:
                    update(work, task_id=task)
            deadline = time.monotonic() + 600
            while time.monotonic() < deadline:
                result = studio("tripo_get_model_task", {"task_id": state["task_id"]})
                result = result.get("task", result)
                task_status = str(result.get("status")).lower()
                if task_status in ("success", "succeeded", "completed") and result.get("model_ids"):
                    model = result["model_ids"][0]
                    break
                if task_status in ("fail", "failed", "cancel", "cancelled", "canceled", "error", "expire", "expired"):
                    with LOCK:
                        update(work, terminal_failure=True)
                    raise WorkflowError("Studio reported that the original task ended without a model.")
                time.sleep(10)
            else:
                raise WorkflowError("Tripo is still processing. Retry to check the same task.")
            raw = download_studio_model(model, directory)
        mark(1, "Completed")
        mark(2, "Processing")
        if not converted.is_file():
            blender(raw, converted)
        mark(2, "Completed")
        mark(3, "Processing")
        if not preview.is_file():
            blender(converted, "--preview-only", "--thumbnail", preview)
        mark(3, "Completed")
        mark(4, "Processing")
        data = converted.read_bytes()
        path = f'{work["pet"].name}/{sha256(data).hexdigest()}.glb'
        upload(work, path, "model/gltf-binary", data)
        model = attach_to_case(work, path=path)
        upload(work, path[:-4] + ".png", "image/png", preview.read_bytes())
        mark(4, "Completed")
        with LOCK:
            update(work, phase="review", model_id=model)
    except Exception:
        mark(active_stage, "Failed")
        raise


def blender(*arguments):
    # Publish only completed outputs. A restart never mistakes a partial file for a checkpoint.
    destination = Path(arguments[-1])
    temporary = destination.with_name("in-progress" + destination.suffix)
    temporary.unlink(missing_ok=True)
    result = subprocess.run(
        [CONFIG.blender, "--background", "--python-exit-code", "1", "--python",
         str(SCRIPTS / "normalize_body_model.py"), "--",
         *map(str, arguments[:-1]), str(temporary)],
        capture_output=True, timeout=300,
    )
    if result.returncode or not temporary.is_file():
        raise WorkflowError("Blender failed to process the model. The downloaded Tripo output was kept.")
    temporary.replace(destination)


def upload(work, path, mime, data):
    url = f"/storage/v1/object/patient-models/{path}"
    result = backend(work, "POST", url, data=data, headers={"Content-Type": mime, "x-upsert": "false"})
    if not result.ok:
        existing = backend(work, "GET", f"/storage/v1/object/authenticated/patient-models/{path}")
        if not existing.ok or existing.content != data:
            raise WorkflowError(f"Supabase could not save the {mime} file. Sign in again if your session expired, then retry.")


def run(work, operation):
    try:
        operation(work)
    except Exception as error:
        with LOCK:
            update(work, phase="prepare_failed" if operation == prepare else "generation_failed",
                   error=str(error) if isinstance(error, WorkflowError) else "The laptop could not finish this step. Retry to resume saved work.")
        print(f"Patient generation step failed: {type(error).__name__}", flush=True)
    finally:
        with LOCK:
            ACTIVE.discard(work["id"])


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, code, value, mime="application/json"):
        data = value if isinstance(value, bytes) else json.dumps(value).encode()
        self.send_response(code)
        self.send_header("Content-Type", mime)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def dispatch(self):
        try:
            _, case_id, action = self.path.strip("/").split("/")
            case_id = str(UUID(case_id))
            authorization = self.headers.get("Authorization", "")
            if not authorization.startswith("Bearer "):
                return self.reply(401, {"error": "Sign in again."})
            work = {"id": case_id, "authorization": authorization}
            role = backend(work, "POST", "/rest/v1/rpc/get_my_role", json={})
            if not role.ok or role.json() not in ("vet", "head_vet"):
                return self.reply(403, {"error": "Veterinarian access required."})
            case = backend(work, "GET", "/rest/v1/cases", params={"id": "eq." + case_id, "select": "pet_id"})
            if not case.ok or not case.json():
                return self.reply(404, {"error": "Case unavailable."})
            with LOCK:
                case_dir = CONFIG.data / "cases" / case_id
                pet = CONFIG.data / "pets" / str(UUID(case.json()[0]["pet_id"]))
                case_dir.mkdir(parents=True, exist_ok=True)
                pet.mkdir(parents=True, exist_ok=True)
                state_file = case_dir / "workflow.json"
                state = json.loads(state_file.read_bytes()) if state_file.is_file() else {"phase": "photos"}
                work.update(case=case_dir, pet=pet, state=state)
                if self.command == "GET":
                    return self.read_asset(work, action)
                if case_id in ACTIVE:
                    raise WorkflowError("This case already has an operation in progress.")
                self.change(work, action)
                return self.reply(200, self.public_status(work))
        except (ValueError, FileNotFoundError):
            return self.reply(404, {"error": "Requested asset is unavailable."})
        except WorkflowError as error:
            return self.reply(409, {"error": str(error)})
        except (OSError, requests.RequestException):
            return self.reply(502, {"error": "The laptop could not complete the request."})

    do_GET = do_POST = do_PUT = do_DELETE = dispatch

    def public_status(self, work):
        state = work["state"]
        fields = {key: state[key] for key in (
            "phase", "preparation", "stages", "error", "model_id", "terminal_failure"
        ) if key in state}
        if work["id"] not in ACTIVE and fields["phase"] in ("preparing", "generating"):
            fields["phase"] = "prepare_failed" if fields["phase"] == "preparing" else "generation_failed"
            fields["error"] = "Processing stopped on the laptop. Retry to resume saved work."
            fields["stages"] = ["Failed" if item == "Processing" else item for item in fields.get("stages", [])]
        fields["photos"] = [angle for angle in ANGLES if (work["pet"] / (angle + ".jpg")).is_file()]
        fields["saved_photo"] = (work["pet"] / "approved.png").is_file()
        fields["generation_error"] = CONFIG.studio_error
        assets = [work["pet"] / (angle + ".jpg") for angle in ANGLES] + [work["pet"] / "approved.png"]
        fields["revision"] = ":".join(
            [state.get("photo", ""), fields["phase"]]
            + [str(asset.stat().st_mtime_ns) if asset.is_file() else "" for asset in assets]
        )
        return fields

    def read_asset(self, work, action):
        if action == "status":
            return self.reply(200, self.public_status(work))
        if action in ANGLES:
            return self.reply(200, (work["pet"] / (action + ".jpg")).read_bytes(), "image/jpeg")
        if action == "approved":
            return self.reply(200, (work["pet"] / "approved.png").read_bytes(), "image/png")
        if action == "approved-original":
            return self.reply(200, (work["pet"] / "approved-original.jpg").read_bytes(), "image/jpeg")
        if action in ("original", "prepared") and work["state"].get("photo"):
            extension = ".jpg" if action == "original" else ".png"
            mime = "image/jpeg" if action == "original" else "image/png"
            return self.reply(200, (work["case"] / (work["state"]["photo"] + extension)).read_bytes(), mime)
        raise FileNotFoundError

    def change(self, work, action):
        state, pet = work["state"], work["pet"]
        if action in ANGLES and self.command in ("PUT", "DELETE"):
            target = pet / (action + ".jpg")
            if self.command == "DELETE":
                target.unlink(missing_ok=True)
            else:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= MAX_PHOTO:
                    raise WorkflowError("Select a photograph under 10 MB.")
                try:
                    with Image.open(BytesIO(self.rfile.read(size))) as image:
                        image = ImageOps.exif_transpose(image).convert("RGB")
                        image.thumbnail((2048, 2048))
                        output = BytesIO()
                        image.save(output, format="JPEG", quality=90)
                    atomic(target, output.getvalue())
                except (OSError, ValueError, Image.DecompressionBombError):
                    raise WorkflowError("Use a readable full-body photograph.")
            return
        if self.command != "POST":
            raise FileNotFoundError
        can_start_paid_work = action in ("prepare", "retry-preparation", "reprocess", "generate", "generate-saved") or (
            action == "retry-generation" and not state.get("submitted")
        )
        if can_start_paid_work and CONFIG.studio_error:
            raise WorkflowError(CONFIG.studio_error)
        if action in ("prepare", "retry-preparation", "reprocess", "generate", "generate-saved") and state.get("job"):
            if state.get("phase") in ("generating", "generation_failed") and not state.get("terminal_failure"):
                raise WorkflowError("Resume the existing model job before starting another.")
        if action in ("prepare", "retry-preparation", "reprocess"):
            check_rollout(work)
            if action == "retry-preparation":
                key = state.get("photo")
                if not key:
                    raise WorkflowError("Select the left-side photograph first.")
            else:
                photo = (pet / "left.jpg").read_bytes()
                key = sha256(photo).hexdigest() if action == "prepare" else uuid4().hex
                atomic(work["case"] / (key + ".jpg"), photo)
            update(work, phase="preparing", photo=key, error="", preparation="Preparing neutral pose with Bria…")
            operation = prepare
        elif action in ("generate", "generate-saved", "retry-generation"):
            check_rollout(work)
            if action == "retry-generation":
                if not state.get("job") or state["phase"] == "review" or state.get("terminal_failure"):
                    raise WorkflowError("There is no incomplete model request.")
            else:
                if action == "generate":
                    if state["phase"] != "prepared":
                        raise WorkflowError("Prepare and review the photograph first.")
                    approved = (work["case"] / (state["photo"] + ".png")).read_bytes()
                    original = (work["case"] / (state["photo"] + ".jpg")).read_bytes()
                    atomic(pet / "approved-original.jpg", original)
                    atomic(pet / "approved.png", approved)
                else:
                    approved = (pet / "approved.png").read_bytes()
                if state.get("phase") == "review" and state.get("approved") == sha256(approved).hexdigest():
                    # The same approved input already produced a model for this case: link it again.
                    if state.get("model_id"):
                        attach_to_case(work, model_id=state["model_id"])
                    return
                job = str(uuid4())
                job_directory = work["case"] / job
                job_directory.mkdir()
                atomic(job_directory / "approved.png", approved)
                update(work, job=job, approved=sha256(approved).hexdigest(),
                       stages=["Pending"] * len(STAGES), task_id=None, submitted=False, model_id=None,
                       terminal_failure=False)
            update(work, phase="generating", error="")
            operation = generate
        else:
            raise FileNotFoundError
        ACTIVE.add(work["id"])
        Thread(target=run, args=(work, operation), daemon=True).start()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", required=True, type=Path, help="Private working directory outside Git.")
    parser.add_argument("--blender", required=True, help="Path to Blender executable.")
    parser.add_argument("--bria-env", help="Existing external Bria environment file.")
    parser.add_argument("--codex", default=shutil.which("codex.exe") or shutil.which("codex") or
                        os.environ.get("CODEX_CLI_PATH") or "codex")
    parser.add_argument("--check-tripo", action="store_true", help="Verify one read-only Studio call and exit.")
    parser.add_argument("--port", type=int, default=8765, help="Use 8765 with the Android demo build.")
    CONFIG = parser.parse_args()
    CONFIG.data = CONFIG.data.resolve()
    if SCRIPTS.parent.parent in (CONFIG.data, *CONFIG.data.parents):
        parser.error("--data must be outside the project repository")
    CONFIG.data.mkdir(parents=True, exist_ok=True)
    CONFIG.studio_error = ""
    try:
        count = check_studio_delivery()
        print(f"Tripo Studio read-only check: {count} model(s), model download verified.", flush=True)
    except Exception as error:
        CONFIG.studio_error = str(error) if isinstance(error, WorkflowError) else "Unable to verify the Studio download on this laptop."
        print(CONFIG.studio_error, flush=True)
    if CONFIG.check_tripo:
        sys.exit(bool(CONFIG.studio_error))
    CONFIG.supabase = os.environ["VETTERMENT_SUPABASE_URL"].rstrip("/")
    CONFIG.publishable_key = os.environ["VETTERMENT_SUPABASE_KEY"]
    if urlsplit(CONFIG.supabase).scheme != "https":
        parser.error("Use the project's HTTPS Supabase URL.")
    print(f"Patient generation listening on localhost:{CONFIG.port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", CONFIG.port), Handler).serve_forever()
