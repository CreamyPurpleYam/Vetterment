# VETterment

VETterment is a standalone BSIT Android capstone demonstration based on PetHub Veterinary Clinic workflows. Its purpose is academic presentation. Actual clinic operations and integration with PetHub's desktop system are outside scope. The feature scope covers appointments, pet profiles, medical records, prescriptions, treatment progress, and simplified 3D patient visualization. See `WORKFLOW.md` for scope decisions and `TODO.md` for the current roadmap.

## Demo priorities

- Deliver a working demonstration by tomorrow. Complete authentication testing first, then prioritize 3D patient visualization.
- Use the capstone paper as the baseline for required features and follow explicitly approved changes where they supersede the paper. Drop proposed workflow steps that add development time without meeting a documented or approved requirement. Flag substantial undocumented features for a decision.
- Prefer the simplest functional implementation. Reuse existing components and consolidate duplication where practical. Preserve working behavior wherever it fits the finalized requirements. Get approval before removing existing functionality or database records.
- Maintain basic authentication, role permissions, credential handling, input validation, and data integrity. Defer advanced hardening, optimization, unnecessary abstractions, unrelated restructuring, and broad refactors. Avoid new dependencies.

## Workflow

- Check Git status and inspect the relevant code before editing. Preserve existing local changes, including staff-account work and untracked migrations.
- Keep changes scoped and reuse existing navigation, Compose components, and Supabase data functions. In existing screens, follow the Logic, UI Layer, and Functions structure where used.
- Get approval before adding dependencies, applying migrations, changing hosted Supabase configuration or policies, or deploying Edge Functions. Keep credentials and service-role keys out of source and the Android client.
- Verify the affected flows and roles. Use `.\gradlew.bat :app:assembleDebug` on Windows when the Android toolchain is available. Report what actually ran and any gaps.

## Roles and app behavior

- Veterinarian tabs are **Home, Appointments, Patients**. Head Veterinarian shares those clinical screens and adds **Staff**. Admin uses **Home, Employees**. Put profile settings and sign-out in the top-right profile menu. Keep case operations in patient details and use dashboard links for schedules.
- Searchable lists use the order **title, clearable search, relevant filters, list, load more where needed**. Reuse the shared list controls and existing cards. Apply search and filters together and distinguish loading, errors, and empty results.
- Open Patients on **Active Patients** and offer **All Patients** for every registered pet visible to the clinical role. Derive current obligations from existing case stages, medication dates, discharge dates, and upcoming follow-ups. Document data limitations before proposing new fields.
- Admin manages employee accounts, role assignments, deactivation, access, and system maintenance. Admin may view 3D models. Clinical editing and 3D generation are outside Admin permissions.
- Head Veterinarian oversees clinical operations, cases, and schedules. Employee account administration belongs to Admin. Head Veterinarian and Veterinarian are the only roles allowed to generate patient models. Enforce this through both navigation and backend authorization.
- Veterinarians manage clinical records, prescriptions, treatment progress, and visualization annotations. Clinical Staff can enter assigned observations and vitals and assist with appointments. Prescriptions are reserved for veterinarians.
- Pet Owners can edit basic details and report allergies and pre-existing conditions for their own cats and dogs. Keep those entries separate from official diagnoses and identify them as owner-reported. There is no separate veterinary approval workflow for those entries. Owners can view clinic-approved medical summaries, progress, and 3D visualizations. Use **Medical Records** and **Treatment Progress** in owner-facing screens. Limit registration avatars to cats and dogs.
- Appointment options are **Consultation**, **Confinement**, and **Surgery**. App appointments give no queue priority or guaranteed time slot. Emergencies are handled by the clinic. A booking alone never starts treatment. Consultation and veterinarian-initiated follow-ups appear in Medical Records as visit summaries.
- Treatment progress begins after the clinic accepts the pet. Confinement uses **Confined → Recovery → Discharge (Ready for Pick-up)**. Surgery uses **Surgery → Recovery → Discharge (Ready for Pick-up)**. Expose clinic-approved updates to owners and keep detailed treatment protocols and administration logs internal.
- Use PayPal Sandbox for payment testing. Verify payment server-side before showing success.
- The first 3D milestone is to generate and display an untextured cat or dog body model from one prepared photo. Use a neutral standing pose on all fours. Bria photo preparation and Tripo Studio generation are the prototype path. Organ placement comes later. The visualization supports explanation and documentation of veterinarian findings.

Add code reusability and maintainability as ongoing requirements in AGENTS.md and TODO.md.

During each implementation phase:

- Inspect existing reusable components and utility functions before creating new ones.
- Consolidate genuinely duplicated UI components, business logic, validation, and data operations.
- Centralize role permissions, authentication routing, and error handling.
- Standardize shared UI components using the existing VETterment design system.
- Preserve the existing Logic and UI layer separation where practical.
- Avoid unnecessary abstractions, dependencies, and architectural complexity.
- Do not refactor unrelated working features merely for consistency.

Include a dedicated code reusability and maintainability review before final system testing.

