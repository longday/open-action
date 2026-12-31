# Design

## Decisions

1. **The release API, not CI artifacts.** Artifacts need a GitHub account and are signed with a random key each time.
2. **Android's installer through an intent.** It explains the missing permission and always asks the owner. Rejected: silent installation, which Android allows only in some cases.
3. **Only known installers count as sideloading.** A mistake in this direction hides the feature; the opposite would compete with a store.
4. **Requests use the active network directly.** The process can be bound to the camera's Wi-Fi, which has no internet.
5. **Verify before offering.** Android would refuse a package with another signature only after the owner confirmed it.

## Risks / Trade-offs

- [The release key is lost] → no installed copy can be updated; the owner keeps a copy outside GitHub.
- [Google Play restricts the install permission] → a store build must leave it out of the manifest.
