"""Prepare one Tripo input using the Bria edit and U2Net steps from BriaCatTest."""

import argparse
import base64
from io import BytesIO
import mimetypes
import os
from pathlib import Path

import requests
from PIL import Image
from rembg import new_session, remove


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("photo", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--env-file", type=Path, help="Existing Bria .env file outside the repository.")
    args = parser.parse_args()
    if args.env_file is not None:
        from dotenv import load_dotenv

        load_dotenv(args.env_file)
    token = os.getenv("BRIA_API_TOKEN")
    if not token:
        parser.error("Set BRIA_API_TOKEN in the laptop environment.")
    if args.output.suffix.lower() != ".png" or args.output.exists():
        parser.error("Choose a new PNG output path.")
    mime, _ = mimetypes.guess_type(args.photo)
    if mime not in {"image/jpeg", "image/png", "image/webp"}:
        parser.error("Choose a JPEG, PNG, or WebP full-body photo.")

    encoded = base64.b64encode(args.photo.read_bytes()).decode("ascii")
    print("Preparing one neutral standing view with Bria...", flush=True)
    edited = requests.post(
        "https://engine.prod.bria-api.com/v2/image/edit",
        headers={"api_token": token, "Content-Type": "application/json"},
        json={
            "images": [f"data:{mime};base64,{encoded}"],
            "instruction": (
                "Show the same pet in a relaxed, neutral standing quadruped pose "
                "with all four paws on the ground. Preserve its species, build, body "
                "proportions, coat and camera angle. Frame the entire pet, including "
                "its tail and paws, centered against a plain background."
            ),
            "aspect_ratio": "16:9",
            "output_type": "png",
            "sync": True,
        },
        timeout=300,
    )
    edited.raise_for_status()
    image = requests.get(edited.json()["result"]["image_url"], timeout=120)
    image.raise_for_status()
    print("Removing the background...", flush=True)
    with Image.open(BytesIO(image.content)) as source:
        subject = remove(source.convert("RGBA"), session=new_session("u2net"))
    with args.output.open("xb") as output:
        subject.save(output, "PNG")
    print(f"Prepared Tripo input: {args.output}")


if __name__ == "__main__":
    main()
