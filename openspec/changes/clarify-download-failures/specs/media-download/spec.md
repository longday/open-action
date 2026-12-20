# Spec Delta

## Purpose

Defines how Open Action saves camera media to the phone gallery (whole files and trimmed clips), keeps partial
transfers resumable, and tells the user why a file failed so they can decide how to retry.

## ADDED Requirements

### Requirement: Failures carry a classified reason
Every download or trimmed-export job that ends unsaved SHALL be assigned exactly one reason from: connection
lost, storage full, permission denied, camera busy, unsupported, cancelled, or unknown. Unknown SHALL be used
only when no signal supports a specific reason.

#### Scenario: Link drops with no bytes moving
- **WHEN** repeated resume attempts fail at connect or mid-stream with socket, timeout or network-unreachable errors
- **THEN** the job's reason is connection lost

#### Scenario: Phone storage runs out while writing
- **WHEN** writing received bytes to the gallery item fails with a no-space or quota error
- **THEN** the job's reason is storage full, not connection lost

#### Scenario: Gallery refuses access
- **WHEN** creating, opening or updating the gallery item fails with a security or access-denied error
- **THEN** the job's reason is permission denied

#### Scenario: Camera answers but will not serve the file
- **WHEN** the camera answers 404 or a 5xx status on every attempt until the no-progress limit is reached
- **THEN** the job's reason is camera busy

#### Scenario: Clip cannot be trimmed
- **WHEN** a trimmed export finds no audio or video track, the muxer rejects a track, or the trim range is invalid
- **THEN** the job's reason is unsupported

#### Scenario: Camera rejects the request outright
- **WHEN** the camera answers a non-transient 4xx status other than 404
- **THEN** the job's reason is unsupported

#### Scenario: Worker is interrupted
- **WHEN** the download thread is interrupted while a job is running or waiting between resume attempts
- **THEN** the job's reason is cancelled and no further jobs in the run are started

#### Scenario: Nothing identifies the cause
- **WHEN** a job fails with an exception that matches no known signal
- **THEN** the job's reason is unknown and the exception type is written to the log

### Requirement: Failure reason is shown next to retry
After a run that leaves failed jobs, the download progress area SHALL show the reason for the failed file(s)
in the user's language, including the file name for the first failure and how many more failed, alongside the
Download control that retries them. The text SHALL stay visible until the next run starts.

#### Scenario: Single failure
- **WHEN** a run finishes with one failed file whose reason is storage full
- **THEN** the progress area shows that file's name with a storage-full message that tells the user to free space and tap Download
- **AND** the area is not hidden after the usual 3-second delay

#### Scenario: Several failures with different reasons
- **WHEN** a run finishes with three failed files
- **THEN** the first failure's name and reason are shown with a "+2 more" count and every failure's reason is written to the log

#### Scenario: Next run clears the failure
- **WHEN** the user taps Download again
- **THEN** the failure text is replaced by the new run's progress

#### Scenario: Fully successful run
- **WHEN** a run finishes with no failed files
- **THEN** no failure text is shown and the progress area hides after 3 seconds as before

### Requirement: Failed jobs stay queued and resumable
A job that fails SHALL remain in the download queue. A failed whole-file job SHALL keep its partial gallery
item so the next Download resumes from the bytes already stored, and reason classification SHALL NOT delete
it. A failed trimmed export has no resumable partial and SHALL remove its pending item.

#### Scenario: Retry after connection loss
- **WHEN** a whole-file job fails with connection lost after storing 438 MB and the user taps Download
- **THEN** the transfer continues from 438 MB with a range request rather than restarting

#### Scenario: Retry after storage full
- **WHEN** a job fails with storage full, the user frees space and taps Download
- **THEN** the transfer resumes from the stored partial length

#### Scenario: Gallery open fails for a reason other than a missing item
- **WHEN** reopening the partial gallery item of a whole-file job fails with an access-denied error, even one reported as file-not-found, while the item still exists
- **THEN** the job fails with its classified reason and the next Download still resumes from the stored partial

#### Scenario: Partial item was deleted by the user
- **WHEN** the partial gallery item no longer exists and the user taps Download
- **THEN** the job starts a fresh item from zero

#### Scenario: Camera ignores the resume range
- **WHEN** the camera answers a ranged request with the whole file
- **THEN** the partial item is truncated and the file restarts from zero, and a failed truncate fails the job with a classified reason

#### Scenario: Failed trimmed export
- **WHEN** a trimmed export fails after its pending gallery item was created
- **THEN** that pending item is removed, no partial is kept, and the job stays queued to be exported again from the start

### Requirement: Local retry stops when waiting cannot help
Within a run, the downloader SHALL keep its existing patient resume loop and back-off for connection lost and
camera busy, and SHALL end a job immediately, without further attempts or back-off, for storage full,
permission denied, unsupported and cancelled.

#### Scenario: Storage full ends the job at once
- **WHEN** the first write fails with a no-space error
- **THEN** the job fails without any back-off wait or further camera requests

#### Scenario: Camera busy keeps the patient loop
- **WHEN** the camera answers 500 and then 404 before serving the file
- **THEN** the downloader retries with the existing back-off and the file saves if it recovers within the no-progress limit

#### Scenario: Link drop resumes in the same run
- **WHEN** the camera closes the transfer mid-stream and later serves the remainder
- **THEN** the job saves in the same run and no failure is reported

### Requirement: A job failure never ends the whole run silently
An unexpected exception in one job SHALL be classified as that job's failure and the run SHALL continue with
the remaining jobs, finish with a completion report, and release the download-running state. Best-effort
cleanup errors (closing descriptors, releasing the extractor or muxer, deleting an abandoned pending item) SHALL
NOT change a job's reason or surface to the user.

#### Scenario: Unexpected exception in the first job
- **WHEN** completing the first of three jobs throws an unexpected exception
- **THEN** that job is reported failed with a reason and the other two jobs still run

#### Scenario: Cleanup error after a failure
- **WHEN** closing the file descriptor after a failed job also throws
- **THEN** the job keeps its original reason and the cleanup error is not shown to the user
