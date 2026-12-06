# VETterment workflow

VETterment is an academic capstone demonstration based on PetHub workflows. Actual clinic operations are outside scope. The immediate goal is a working demonstration by tomorrow.

## Decide what to build

1. Start with the capstone paper for required features. Apply explicitly approved changes where they supersede the paper. Use `AGENTS.md` for current role and workflow rules and `TODO.md` for priorities and open decisions.
2. Remove unnecessary steps from proposed workflows when they add development time without meeting a documented or approved requirement. Flag substantial undocumented features for clarification. General usefulness to a real clinic does not establish scope.
3. Prefer the simplest working path. Reuse existing UI, navigation, and data operations where practical. Keep basic authentication, role permissions, input validation, and data integrity. Defer advanced hardening, optimization, extra abstractions, and unrelated refactors.
4. Preserve working functionality that fits finalized requirements. Get approval before removing any existing functionality or database records, and follow the approval rules in `AGENTS.md` for hosted changes.

## Owner-reported health information

Allergies and pre-existing conditions are clinic-managed. Owners see them on their pet's profile as read-only fields and cannot edit them; veterinary staff record them. Owners can still edit basic pet details. The rules for sharing clinical records and treatment updates still apply.

## Demo sequence

1. Prioritize working 3D generation and Android display immediately. Defer the revised booking, pet profile, and medical case workflows until that milestone works.
2. Reuse existing database structures, screens, and components. Keep inspection targeted and avoid broad audits, unnecessary refactoring, and additional features.

## Appointment booking

- A booking is a paid transaction for **Consultation (PHP 400)**, **Confinement (PHP 700)**, or **Surgery (PHP 700)**. Owners choose a future visit date only. Same-day booking is unavailable, and accommodation remains first-come, first-served.
- Use **Confirmed**, **Completed**, and **Cancelled**. Confirm after server-side payment verification and retire **Checked In**. Prefer actual PayPal payments when supported by the available account and integration, with Sandbox as fallback.

## Pet profiles and medical cases

- Support owner-uploaded profile pictures with species-appropriate emoji defaults. Link directly to current treatment, ongoing medication, and upcoming follow-ups while retaining access to historical medical records.
- Give each medical case its own details screen with patient information, attending veterinarian, clinical findings, diagnosis, observations, treatment plan, prescriptions, and applicable 3D visualization.
- Case statuses are **Active**, **Completed**, and **Cancelled**. Consultation needs no treatment timeline. Confinement follows **Confined → Recovery → Discharge (Ready for Pick-up)**. Surgery follows **Surgery → Recovery → Discharge (Ready for Pick-up)**. Only Confinement and Surgery cases are claimed by a veterinarian and advanced; other records have no timeline. Record actual discharge separately from readiness for pickup.
- Prescriptions live in the `prescriptions` table (pet-level, optionally linked to a case) and replace the old `medications` table. Only Veterinarian and Head Veterinarian prescribe; Clinical Staff and owners view. Dose reminders are in-app alarms and never use the phone calendar.
- Veterinarians may complete a case and schedule a linked follow-up. Create the follow-up case when the next examination begins. Show the previous case reference and a summary drawn from its existing clinical information. Preserve prior cases.

## 3D patient visualization

- Only Veterinarian and Head Veterinarian can generate models, after examining the patient and recording clinical findings.
- Use a separate full-body pet photograph. Remove the background and use Bria to prepare a standardized neutral standing image solely for Tripo. Generate a body model from that single image, convert to GLB if needed, and display it in Android.
- Store the left, right, front, and back slots as reusable patient references. Only the left-side photograph feeds generation. Review the original and standardized image and confirm before submitting the Studio job.
- Reuse existing models or approved left-side photographs across cases. Review a newly saved model before applying it to a case. Each case retains its linked version until explicitly changed. Keep anatomical findings and highlights case-specific.
- The [laptop worker](tools/3d/README.md) runs Bria, Tripo Studio MCP, Blender, and private model storage. GLB and PNG imports are development tools available in debug builds.

## Navigation and list screens

- Veterinarian uses Home, Appointments, and Patients. Head Veterinarian uses the same clinical screens and adds Staff, with schedule management linked from Home and Staff. Admin uses Home and Employees for account actions. Open profile settings and sign-out from the top-right menu.
- Patient details link to records, prescriptions, treatment progress, follow-up consultations, and the future 3D view. Use the existing records and treatment screens for clinical actions.
- Searchable lists start with the title, then clearable search, filters, results, and load more for longer results. Combine search and filters before paging the results. Reuse the shared controls and display loading, empty, and error states.
- Active Patients is the default. Keep pets active while they are undergoing treatment, awaiting pickup, taking prescribed medication, or awaiting follow-up. Use existing case, discharge, prescription, and appointment data. All Patients includes registered pets with no current treatment.
