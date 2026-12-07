# VETterment — Paper vs. App: Required Changes and Defense Prep

Compared: `(nov 13) FT-CRD-190-00_IT_IS_MONZON_FINAL chapter 2.pdf` (the only paper copy in the repo) against the app code at commit 9206578 (unchanged since the QA audit).

Legend:
- **REWRITE**: the paper says it, the app doesn't. Change the paper.
- **DECIDE**: the paper problem statement depends on it. Either build a small version or reword the problem.
- **OK**: the paper and the app already agree.

---

## A. Decisions to make first (these change what the paper may claim)

| # | Paper claim | App today | Recommendation |
|---|---|---|---|
| A1 | Problem #1 (printed confinement records) and the "Confinement Medical Record (CMR)" module. Medication administration records and confinement observations are recorded digitally (Purpose, Objective 3, Scope, DFD process 3). | The CMR is partly there: a confined case has a timeline, progress notes, diagnosis, treatment plan, medication instructions, prescriptions, a discharge summary, and expected and actual discharge dates. There is **no medication-administration log** ("given at 08:00 by X") and **no observation log**. | **DECIDE.** This is the first problem in the paper, so panelists will check it. Option 1 (recommended): add one small "Confinement log" on confinement and surgery cases, with time, entry type (Observation or Medication given), and note, entered by staff and visible only to staff. That is one table and one list. Option 2: reword problem #1 and the module so the CMR is described as the case record (timeline + progress notes + clinical details + prescriptions + discharge). |
| A2 | "Pet owners can receive notifications" (Purpose, Login module). | The only notifications are medicine-dose reminders on the phone. Owners see treatment status when they open the app. | **REWRITE** to: "medicine reminders are delivered as on-device notifications; treatment progress is viewed in the app." Adding push notifications is a larger change; don't add it now. |
| A3 | "Administrative Management **and Reporting**", "generates reports", "inventory status", "system activity". | Admin manages employees (create, edit name and role, deactivate). The head vet has an overview dashboard with live counts and manages vet schedules. There are no reports, no inventory and no activity log. | **REWRITE**: drop inventory and the activity log entirely. For "Reporting", either rename the module to "Administrative Management and Monitoring" and call the dashboards "summary counts", or (small build) add one read-only summary screen of appointments and cases per date range. CLAUDE.md still lists the module as "Administrative Management and Reporting", so the title must be decided once. |

## B. Section-by-section rewrite list

### Introduction, Purpose and Description
- B1. "stages such as consultation, testing, treatment, confinement, recovery, and discharge" → Only **Confinement** (Confined → Recovery → Discharge (Ready for Pick-up)) and **Surgery** (Surgery → Recovery → Discharge (Ready for Pick-up)) have a timeline. A consultation is recorded as a completed visit (vitals, complaint, findings, diagnosis, plan) in the pet's medical records.
- B2. "Veterinary personnel can provide updates... pet owners receive notifications" → The vet advances the case stage. The owner sees the timeline, assigned vet, discharge dates and discharge summary. See A2.
- B3. "medication inventory monitoring" → remove.
- B4. 3D paragraph: keep the idea, but replace "identify injuries..." with "the veterinarian marks findings with labelled, coloured pins". See B9.

### Objectives
- B5. Objective 1 (accounts):
  - Roles are **Admin, Head Veterinarian, Veterinarian, Clinical Staff, Pet Owner**. Replace "veterinary nurses... managers".
  - Remove "account approval". Owners self-register; Admin creates staff accounts.
  - "Profile management" is view-only. There is no change-password or reset-password feature, so either remove the claim or say "view profile".
- B6. Objective 2 (appointments):
  - Booking types are only **Consultation, Confinement, Surgery**. Remove vaccinations, grooming and "other services".
  - Follow-up checkups are scheduled **by the clinic** from the pet profile; owners don't request them.
  - Remove "approve, reschedule". Owner bookings are saved as confirmed. Staff check in, mark no-show or cancel. Owners can cancel.
  - Add: date only, from tomorrow onward, no time slot, first-come-first-served, clinic-wide limit of 10 bookings per day.
- B7. Objective 3 (cases): stages per B1. Prescriptions: medicine, dose, frequency, dose times, duration or until stopped, start date, instructions. Only the Veterinarian or Head Veterinarian prescribes. Mandatory on-device dose reminders. Medication administration and confinement observations follow decision A1.
- B8. Objective 5: follow decision A3.

### Scope
- B9. 3D module:
  - Remove "modifies predefined three-dimensional animal models", "hologram-style" and "Meshy.ai".
  - Actual pipeline: the vet takes a side photo of the pet in the app → Bria AI repositions the pet into a neutral standing pose → rembg removes the background → Tripo AI generates the 3D model from the image → Blender normalizes the model and makes a thumbnail → the model is stored privately in Supabase Storage and linked to the case.
  - The model is plain-coloured and untextured, rotate and zoom only.
  - The vet who claimed the case adds pins (label, one of 6 colours, optional note) to mark findings.
  - It is available only for Confinement and Surgery cases. Owners and clinical staff view it read-only.
  - There is no organ or body-region highlighting.
- B10. Case workflow: remove "pending, under examination, under treatment, completed" as timeline stages. Remove "displays veterinarians, assistants, and nurses"; only the **assigned veterinarian** (who claimed the case) is shown.
- B11. Pet profile: vaccination records are included (vaccine, dose number, date given, next due date, batch, manufacturer, notes; recorded by vets). The owner dashboard shows vaccinations due within 30 days. Pet photos are a cat or dog avatar, not an uploaded photo. Species: cats and dogs only.
- B12. Admin: per A3. Add "Head Veterinarian assigns vet duty schedules (Morning, Afternoon, Graveyard), shown to owners when booking."
- B13. Limitations: add these.
  - Payment is not processed in the app. The doctor's fee (₱400 consultation, ₱700 confinement or surgery) is displayed and paid at the clinic.
  - No push notifications.
  - 3D generation runs on a clinic laptop connected to the phone; it needs internet access for the AI services.
  - No password reset.
  - No integration with PetHub's existing desktop system.

### Methodology / Design / Diagrams
- B14. Context diagram (proposed, Fig. 3): remove payments, transaction details, verification status, digital receipts, inventory and operation reports. Rename "head veterinarian or manager manages staff accounts" → **Admin** manages staff accounts. Head Veterinarian monitors the clinic and manages vet schedules.
- B15. DFD Level 1 (Fig. 4): remove rescheduling, medication administration and observations (unless A1 is built), inventory and reports. Add the Admin as an external entity for user management. 3D process inputs: pet photo + pin labels and notes, not "injury information".
- B16. ERDs (Figs. 5–9) must use the real tables:
  - Accounts → `profiles` (id, full_name, email, role, created_at, deactivated_at). There is no phone or address. Remove the "Pet Owner" sub-entity and the Veterinarian "license number, contact".
  - `pets` (as in the paper; also nickname, photo_url, is_active).
  - `appointments` (also reason, notes, confirmed_by, linked_case_id).
  - `cases`, `case_progress`, `prescriptions`, `vaccinations`, `vet_schedules`.
  - 3D: `pet_body_models` + case link + `case_model_pins`. Not a "Case Visualization model URL / Meshy".
- B17. Technical background: add Tripo AI, Bria AI, rembg, Blender (3D worker in Python on the clinic laptop) and Android AlarmManager reminders. PayPal Sandbox: either drop it or mention it only as "planned / not enabled".

## C. Defense prep: what panelists will probe and the honest answer

1. **"Show me the CMR / medication administration."** This is the weakest point until A1 is decided. If not built, show the confinement case: timeline, progress notes per stage, clinical details, prescriptions, discharge summary.
2. **"Why only 3 appointment types? Where are vaccination and grooming?"** The scope was narrowed with PetHub: walk-in, first-come-first-served. Vaccinations are recorded on the pet profile during a consultation.
3. **"Can two vets edit the same case?"** Only the vet who claimed it can change the 3D model and pins. Be ready: any vet can currently advance a claimed case or edit its clinical details. Say "the head vet or covering vet may advance it". Restricting this to the claiming vet is a small code change if you want it consistent.
4. **"Can a pet owner edit allergies?"** No. Allergies, conditions and weight are read-only in the owner's edit screen. **Caution:** I found no database rule in the repo SQL that blocks an owner from changing these columns directly. If a panelist asks "what stops a modified app?", the honest answer today is "only the app". A small database trigger would close this, but it needs your approval to run.
5. **"How do you prevent overbooking?"** 10 per day, enforced by a database trigger, not just the app. The phone shows live slots taken.
6. **"What if the internet is down?"** Medicine reminders still fire; they are stored on the device and re-armed after a reboot. Everything else needs a connection, because the data is in Supabase.
7. **"Is the 3D model accurate / diagnostic?"** No. It's a simplified visual aid. The vet's pins show the vet's findings; the system never diagnoses.
8. **"Why is the model grey?"** Deliberately simplified and neutral so attention goes to the pins, not the fur. It matches the "not a digital twin" limitation.
9. **"Where does the AI run? Are keys in the app?"** On the clinic laptop worker. The Bria and Tripo credentials stay on the laptop; the phone only sends the photo and its signed-in session.
10. **"Payments?"** Fees are displayed and paid at the clinic. Online payment is a limitation or future work. Don't claim PayPal works: the code is disabled and no screen reaches it.
11. **"Security / roles?"** Five roles. Supabase Auth plus row-level security. Staff accounts can only be created by Admin through a server function. Deactivated staff lose access.
12. **"Forgot password?"** Not included. List it as a limitation, or add Supabase's reset email (small build).

Demo hygiene: seed one pet per case type, one confined case mid-timeline with a 3D model and 3 pins, one active prescription with a reminder about 2 minutes out, and one vaccination due soon. Rehearse the 3D generation live once, with a pre-generated model ready as a fallback.
