# action6-photo-import Specification

## Purpose

Defines how the Action 6 JPG auto-import reports what happened to each photo: the failure reasons it distinguishes, the summary shown to the user, and what is written to the diagnostic log.

## Requirements

### Requirement: Per-file import outcome
The importer SHALL record exactly one outcome for every JPG/JPEG file it attempts in a run: saved, duplicate, or failed with exactly one reason. Files whose extension is not JPG/JPEG SHALL NOT produce an outcome.

#### Scenario: Mixed run keeps every outcome
- **WHEN** a run covers one new photo, one already-imported photo and one photo that fails
- **THEN** the result contains one saved, one duplicate and one failed outcome, and the failed outcome carries a reason

#### Scenario: Non-JPEG files are ignored
- **WHEN** the file list contains a video and a photo
- **THEN** only the photo produces an outcome

### Requirement: Duplicate photos are not failures
A photo already recorded in the import ledger or already present in the target MediaStore folder SHALL be reported as a duplicate and SHALL NOT be counted as failed or trigger the failure summary.

#### Scenario: Photo imported on an earlier run
- **WHEN** a photo's identity is already in the ledger
- **THEN** its outcome is duplicate, nothing is downloaded, and the failed count is unchanged

#### Scenario: Photo present in MediaStore but missing from the ledger
- **WHEN** the target folder already contains the derived file name
- **THEN** its outcome is duplicate and the ledger is updated

### Requirement: Network failure reason
A photo whose download does not complete because the camera connection failed, returned an error status, or ended early SHALL fail with the network reason, and no partial file SHALL remain published.

#### Scenario: Connection drops mid-transfer
- **WHEN** the camera transfer ends before the whole body arrives
- **THEN** the outcome is failed with the network reason and the partial MediaStore entry is deleted

#### Scenario: Camera answers with an error status
- **WHEN** the download reports no usable response
- **THEN** the outcome is failed with the network reason

### Requirement: Storage full failure reason
A photo whose write to phone storage fails because the device has no space left SHALL fail with the storage-full reason, distinct from network failures.

#### Scenario: Out of space while writing
- **WHEN** writing to the destination stream raises an I/O error indicating no space left on device
- **THEN** the outcome is failed with the storage-full reason, even though the HTTP client also reports the transfer as interrupted

#### Scenario: Other storage write error
- **WHEN** MediaStore refuses to create the entry, or writing or finalizing it fails for a reason other than no space
- **THEN** the outcome is failed with the generic storage reason

### Requirement: Permission failure reason
A photo that cannot be saved because Android denies access to the destination SHALL fail with the permission reason.

#### Scenario: MediaStore denies access
- **WHEN** a MediaStore call throws a security exception while saving a photo
- **THEN** the outcome is failed with the permission reason

### Requirement: Unsupported content failure reason
A photo whose transfer completes but whose body is not a complete JPEG SHALL fail with the unsupported reason, SHALL NOT be published, and SHALL NOT be recorded in the ledger.

#### Scenario: Camera returns a non-JPEG body
- **WHEN** a download finishes cleanly but the body is an HTML error page or lacks the JPEG start and end markers
- **THEN** the outcome is failed with the unsupported reason and no MediaStore entry remains

### Requirement: Interrupted runs are not failures
When the camera session closes or becomes inactive during a run, the importer SHALL stop, SHALL report the run as interrupted, and SHALL NOT count the file in progress or the files not yet attempted as failed.

#### Scenario: Session closes during a download
- **WHEN** the session becomes inactive while a photo is downloading
- **THEN** the run is marked interrupted, that photo is not counted as failed, and its partial MediaStore entry is deleted

### Requirement: Failed photos are retried
A photo that failed SHALL NOT be recorded in the import ledger, so a later run attempts it again.

#### Scenario: Failure then success
- **WHEN** a photo fails in one run and succeeds in a later run
- **THEN** it is saved on the later run and recorded in the ledger only then

### Requirement: Failure summary for the user
When a non-interrupted run has at least one failed photo, the app SHALL show the user a summary that includes the saved, duplicate and failed counts and, for each reason that occurred, the number of files and an actionable hint. A run with no failures SHALL keep the short count toast. The summary SHALL be omitted when the session that started the run is no longer current.

#### Scenario: Several reasons in one run
- **WHEN** a run ends with two network failures and one storage-full failure
- **THEN** the summary lists the network reason with count 2 and the storage-full reason with count 1, each with its hint

#### Scenario: Only duplicates and saves
- **WHEN** a run ends with saved and duplicate photos and no failures
- **THEN** only the short toast with the counts is shown and no dialog opens

#### Scenario: Stale session
- **WHEN** the camera session that started the run has been replaced before the run ends
- **THEN** no toast or dialog is shown for that run

### Requirement: Summary ordering and bounds
The summary SHALL order reasons by a fixed priority (storage full, permission, storage, network, unsupported) so the most user-fixable cause appears first, and SHALL list at most three example file names per reason.

#### Scenario: Deterministic order
- **WHEN** a run has failures for network and storage-full reasons in any order of occurrence
- **THEN** storage full is listed before network

#### Scenario: Many failures of one reason
- **WHEN** ten photos fail with the same reason
- **THEN** the count is ten and at most three file names are listed

### Requirement: Import diagnostics in the log
The importer SHALL write one log line per photo that is not saved, giving the file name, the reason or duplicate status, and the exception type when one exists, and SHALL write one run-summary line with the counts. Log lines SHALL NOT contain the camera address or location data.

#### Scenario: Failure is logged with its reason
- **WHEN** a photo fails with the storage-full reason
- **THEN** a log line names the file, the reason and the exception type

#### Scenario: Camera address is not logged
- **WHEN** a run completes
- **THEN** no log line from the run contains the camera address

### Requirement: Localized feedback strings
Every new user-facing string for the summary SHALL exist in English, German, Spanish, Russian, Ukrainian and Simplified Chinese, and SHALL NOT suppress missing-translation lint.

#### Scenario: Lint passes
- **WHEN** lint runs on the project
- **THEN** it reports no missing translations for the new strings

### Requirement: Padded JPEG completion
The importer SHALL accept a completed JPEG transfer with a start marker and a final end marker followed by zero or more zero bytes. It MUST preserve the entire payload and apply existing duplicate checks.

#### Scenario: Padded camera file
- **WHEN** the camera returns a complete JPEG with 872 zero bytes after the final FF D9, including when markers and padding cross read boundaries
- **THEN** the first import saves the original bytes including EXIF and padding, and a subsequent import with the saved copy present reports a duplicate

#### Scenario: Invalid body or failed fetch
- **WHEN** the start or end marker is missing, a nonzero trailer follows the final end marker, or the transfer fails despite a complete-looking body
- **THEN** no photo is published or recorded as imported, and a transfer failure takes precedence over content validation
