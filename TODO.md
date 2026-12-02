# VETterment To-do

## Demo priorities

- Deliver a working academic capstone demo by tomorrow. Use the paper as the baseline, follow explicitly approved workflow changes, and flag substantial undocumented work for clarification. See [WORKFLOW.md](WORKFLOW.md) for scope controls.
- **Next implementation priority:** working 3D generation and Android display. Defer the revised appointment, pet profile, and medical case workflows until the first 3D milestone works. Reuse existing data and screens, and keep inspection targeted.

## 3D patient visualization

- [x] Add optional case-based GLB viewing, import, and reuse. Apply private Storage and verify hosted upload, download, case version history, and owner access with synthetic records. Blender conversion and the Android build passed.
- [x] Implement the four-step Android generation and review flow, laptop worker, and private hosted preview and model registration. Verify the worker's unattended Studio listing, the hosted role and case-link guards, background removal from a saved Bria image, and Blender preview and storage-retry handling with the existing cat model.
- [x] Verify unattended Studio listing, asset lookup, and download through the local Codex MCP RPC without a model turn. Convert the downloaded Studio FBX to the Android-compatible GLB with Blender.
- [ ] Test camera, gallery, resume, review, case application, and owner viewing on-device. Verify one full Bria and Studio run after credit use is approved. The existing model is available for no-credit viewing or debug import.
- [ ] Add case-specific findings and highlights in the later visualization phase.

## Phase 1 audit findings

- [x] Block new duplicate active cases in Android and with the hosted case guard. Four patients already had two active cases each. Review those records manually. The rollout preserved all existing records and links.

- [x] Trace employee creation and login against Android and hosted Supabase. Eight employee Auth accounts lack email identities and have never signed in. The deployed identity helper writes to a generated column, which causes fresh provisioning to roll back. The exact historical password sign-in error remains unverified.
- [x] Compare deployment with local SQL. The hosted migration ledger is empty, but the live staff RPC and helper contain the second November 26 fix. Hosted policies include legacy rules absent from local SQL. Use the live definitions and grants as the rollout baseline.
- [x] Confirm authorization gaps. Self-service users can write their own role, privileged functions inherit public execution, Head Veterinarian can mutate employee profiles, and Admin inherits clinical writes. No hosted profile currently has the Admin role.
- [x] Confirm transition gaps. Admin and Head Veterinarian share an Android dashboard. Profile deletion leaves the Auth account and can affect references. Legacy roles drift between app and database, and error handling can obscure the failed step.

## Phase 1 roadmap

- [x] Prepare a local Android account patch and a hosted SQL proposal. Reuse the existing roster and account forms, give Admin a separate route, and keep the Head Veterinarian roster read-only.
- [x] Apply hosted migration `20261202122715`. Repair eight employee Auth records in place and verify all 19 existing UUIDs and password values are unchanged. Check that direct role updates, profile deletion, and anonymous provisioning are blocked.
- [x] Verify the five populated clinical table counts match preflight and check reads under Head Veterinarian, Veterinarian, Clinical Staff, and a Pet Owner session. Schedules and payments are empty on the hosted project, so sample workflows still need manual tests.
- [x] Check data conflicts. No duplicate Auth or profile emails and no legacy roles remain. One existing Pet Owner has a profile email that differs from its Auth email. The shared UUID and Auth identity are intact, and the migration did not change either email.
- [x] Verify the dedicated Admin Auth identity and attach its active Admin profile. Confirm roster access, clinical role exclusion, and the Admin-only provisioning guard in hosted database checks.
- [ ] Run the Android demo checklist. Test Admin sign-in and employee creation, editing, and deactivation, one repaired employee's password sign-in, and existing owner and clinical workflows.
- [ ] After the demo, migrate employee provisioning to a server-side Auth Admin API and review account code reusability before final system testing.

## Clinical navigation and lists

- [x] Share Veterinarian and Head Veterinarian clinical screens. Add Admin Home and Employees, role-specific dashboards, and the shared profile menu.
- [x] Add Active Patients and All Patients, patient-centered clinical links, and shared clearable search, filters, and load-more controls on the main entity lists.
- [ ] Smoke-test role tabs, schedule access, appointment and employee actions, combined search and filters, and case navigation on Android.
- [ ] Validate active-list fixtures once the revised workflow is in place. Keep pets active through treatment, pickup, ongoing prescriptions, or upcoming follow-up. Preserve historical records.

## After the initial 3D milestone

- [ ] **Paid bookings.** Add future-date-only Consultation (PHP 400), Confinement (PHP 700), and Surgery (PHP 700) with first-come, first-served accommodation. Use Confirmed, Completed, and Cancelled. Retire Checked In. Verify PayPal server-side before confirming. Prefer live PayPal if supported, with Sandbox fallback. The required hosted payment functions and `payment_attempts` were absent at the last check.
- [ ] **Pet profiles.** Add owner-uploaded pictures with species emoji defaults and shortcuts to active cases, ongoing medication, and upcoming follow-ups. Retain medical history.
- [ ] **Medical cases.** Reuse the details screen for patient, veterinarian, findings, diagnosis, observations, plan, prescriptions, and applicable 3D. Use Active, Completed, and Cancelled separately from the treatment timelines in WORKFLOW.md. Distinguish actual discharge from readiness for pickup.
- [ ] **Linked follow-ups.** Let veterinarians complete a case and schedule a linked follow-up. Create the next case when examination begins. Show the previous case reference and clinical summary while preserving its records.
- [ ] **Demo data.** Prepare synthetic case, prescription, and schedule examples for the role walkthrough. The hosted schedule table was empty during the review.
- [ ] **Clinical access.** Restrict owner reads to the summaries and progress intended for sharing. Limit Clinical Staff writes to assigned work, since current case update and progress insert policies allow any clinical staff member. Keep the implementation focused on these access rules.
- [ ] Replace owner-facing **Cases** labels with **Medical Records** or **Treatment Progress** where appropriate. Verify that consultation summaries and confinement or surgery timelines appear in the intended views.
- [ ] Prevent partial saves and duplicate submissions. Confirm before discarding unsaved changes when users cancel or navigate back.
- [ ] Keep owner editing of allergies and pre-existing conditions for their own pets. Label these fields as owner-reported and keep official diagnoses under veterinary control. Skip a separate veterinary approval process for owner reports. Verify cat and dog registration avatars.

## Historical documentation follow-up

- [ ] Refresh role and data-flow diagrams to reflect the separate Admin and Head Veterinarian roles, owner self-registration, the current appointment and case lifecycle, and hosted Auth linked to `profiles`.
- [ ] Confirm the final scope of notifications, medication reminders, structured confinement observations and administration logs, inventory, reports, and receipts before adding implementation work. These appear in the historical PDF and lack verified end-to-end workflows.

