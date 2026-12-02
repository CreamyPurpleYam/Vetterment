# VETterment workflow

VETterment is an academic capstone demonstration based on PetHub workflows. Actual clinic operations are outside scope. The immediate goal is a working demonstration by tomorrow.

## Decide what to build

1. Start with the capstone paper for required features. Apply explicitly approved changes where they supersede the paper. Use `AGENTS.md` for current role and workflow rules and `TODO.md` for priorities and open decisions.
2. Remove unnecessary steps from proposed workflows when they add development time without meeting a documented or approved requirement. Flag substantial undocumented features for clarification. General usefulness to a real clinic does not establish scope.
3. Prefer the simplest working path. Reuse existing UI, navigation, and data operations where practical. Keep basic authentication, role permissions, input validation, and data integrity. Defer advanced hardening, optimization, extra abstractions, and unrelated refactors.
4. Preserve working functionality that fits finalized requirements. Get approval before removing any existing functionality or database records, and follow the approval rules in `AGENTS.md` for hosted changes.

## Owner-reported health information

Owners may report and edit allergies and pre-existing conditions for their own pets. Label these entries as owner-reported and keep them separate from official diagnoses, which remain under veterinary control. Owner reports do not require a separate veterinary approval workflow. The rules for sharing clinical records and treatment updates still apply.

## Demo sequence

1. Prioritize working 3D generation and Android display immediately. Defer the revised booking, pet profile, and medical case workflows until that milestone works.
2. Reuse existing database structures, screens, and components. Keep inspection targeted and avoid broad audits, unnecessary refactoring, and additional features.

## Appointment booking

- A booking is a paid transaction for **Consultation (PHP 400)**, **Confinement (PHP 700)**, or **Surgery (PHP 700)**. Owners choose a future visit date only. Same-day booking is unavailable, and accommodation remains first-come, first-served.
- Use **Confirmed**, **Completed**, and **Cancelled**. Confirm after server-side payment verification and retire **Checked In**. Prefer actual PayPal payments when supported by the available account and integration, with Sandbox as fallback.

## Pet profiles and medical cases

- Support owner-uploaded profile pictures with species-appropriate emoji defaults. Link directly to current treatment, ongoing medication, and upcoming follow-ups while retaining access to historical medical records.
- Give each medical case its own details screen with patient information, attending veterinarian, clinical findings, diagnosis, observations, treatment plan, prescriptions, and applicable 3D visualization.
- Case statuses are **Active**, **Completed**, and **Cancelled**. Consultation needs no treatment timeline. Confinement follows **Monitoring → Recovering → Ready for Pickup**. Surgery follows **Admitted → Waiting for Surgery → Surgery in Progress → Recovering → Ready for Pickup**. Record actual discharge separately from readiness for pickup.
- Veterinarians may complete a case and schedule a linked follow-up. Create the follow-up case when the next examination begins. Show the previous case reference and a summary drawn from its existing clinical information. Preserve prior cases.

## 3D patient visualization

- Only Veterinarian and Head Veterinarian can generate models, after examining the patient and recording clinical findings.
- Use a separate full-body pet photograph. Remove the background and use Bria to prepare a standardized neutral standing image solely for Tripo. Generate a body model from that single image, convert to GLB if needed, and display it in Android.
- Reuse the body model across cases where appropriate. Keep anatomical findings and highlights case-specific. AI-generated profile pictures, multi-view galleries, and extra photography features are outside scope.
- Demo import uses **Medical Case → Manage visualization**. Select a full-body photo and save a copy for the laptop. In the existing Bria Python environment, run `python tools/3d/prepare_body_photo.py PHOTO prepared.png --env-file EXTERNAL_BRIA_ENV`. Generate one body from the resulting PNG in Tripo Studio and export it. Use a new output path for each run.
- Normalize the Studio export and render its preview with `blender --background --factory-startup --python-exit-code 1 --python tools/3d/normalize_body_model.py -- MODEL output.glb --thumbnail output.png`. Import the GLB first, then use **Attach PNG preview** on the saved case model. For a no-credit demo, use the GLB and PNG in `tools/3d/demo`. Android verifies the model file before linking it to the case.

## Navigation and list screens

- Veterinarian uses Home, Appointments, and Patients. Head Veterinarian uses the same clinical screens and adds Staff, with schedule management linked from Home and Staff. Admin uses Home and Employees for account actions. Open profile settings and sign-out from the top-right menu.
- Patient details link to records, prescriptions, treatment progress, follow-up consultations, and the future 3D view. Use the existing records and treatment screens for clinical actions.
- Searchable lists start with the title, then clearable search, filters, results, and load more for longer results. Combine search and filters before paging the results. Reuse the shared controls and display loading, empty, and error states.
- Active Patients is the default. Keep pets active while they are undergoing treatment, awaiting pickup, taking prescribed medication, or awaiting follow-up. Use existing case, discharge, prescription, and appointment data. All Patients includes registered pets with no current treatment.
