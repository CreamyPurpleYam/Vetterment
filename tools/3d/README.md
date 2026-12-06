# Laptop 3D worker

Run on the laptop under the Windows account that authorized Tripo Studio in Codex. Use the same Python environment as `prepare_body_photo.py` with requests, Pillow, rembg, and python-dotenv. Use Blender 5.2 or the installed version that can import the Studio GLB.

Set `VETTERMENT_SUPABASE_URL` and `VETTERMENT_SUPABASE_KEY` to the project URL and public client key in the worker terminal. Use the existing Bria .env file outside the repository. The worker checks each Android session against Supabase and never needs the service-role key.

```powershell
$workerBase = Join-Path $env:LOCALAPPDATA 'VETterment3D'
$workerData = Join-Path $workerBase 'data'
$workerPython = Join-Path $workerBase 'venv\Scripts\python.exe'
$blender = 'C:\Program Files\Blender Foundation\Blender 5.2\blender.exe'
$bria = Join-Path $env:USERPROFILE 'OneDrive\ドキュメント\BriaCatTest\.env'
& $workerPython tools/3d/patient_generation_server.py --data $workerData --blender $blender --check-tripo
adb reverse tcp:8765 tcp:8765
& $workerPython tools/3d/patient_generation_server.py --data $workerData --blender $blender --bria-env $bria
```

If Codex is missing from PATH, pass its executable with `--codex`. The worker calls Studio MCP through the local Codex app-server RPC using the existing Studio authorization. It sends no model turns. Leave the worker running and the demo phone connected by USB. The worker listens on laptop loopback only. Reconnect the ADB reverse mapping after reconnecting USB if needed.

Original and approved photographs are reusable across cases for the same patient on this laptop. Job checkpoints, including the Studio task ID when confirmed, also live in the worker data directory. Model versions and previews are stored in private Supabase storage. A finished model is linked to its case automatically (there is no separate apply step). Only the vet who claimed a Confinement or Surgery case can generate its model. The worker requires the hosted SQL in [case_visualization_generation_review.sql](../../supabase/case_visualization_generation_review.sql) and [20261206030000_case_visualization_access_and_pins.sql](../../supabase/migrations/20261206030000_case_visualization_access_and_pins.sql). Restart the worker after updating this script.

The worker checks an existing Studio asset and its download on startup. Studio may return a binary FBX or GLB. Both go through the same Blender conversion pipeline. If the startup check fails, photo capture, photo reuse, and saved-model viewing remain available. Paid preparation and new generation stay disabled until a restart passes the check.

Preparing a new photograph calls Bria. Confirming generation submits one Studio job. If a later step fails, retry unfinished stages. An unconfirmed submission is checked against its original Studio request.
