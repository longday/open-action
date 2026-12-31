# Spec Delta

## Purpose

Move camera recordings to the phone, process them and deliver them to a chosen folder in one owner-started run.

## ADDED Requirements

### Requirement: Saved scenarios
The app SHALL let the owner create, edit, delete and start named scenarios. A scenario holds the output folder, GPS tagging, splitting with an exact part size, storage limit in percent and whether originals are removed from the camera. Folder, GPS tagging and splitting MUST be independent. Without a chosen folder, files go to `Open Action` in the phone's media folders. GPS tagging MUST be on in a new scenario. Removal MUST be off by default and MUST require confirmation when enabled.

#### Scenario: Repeated run
- **WHEN** the owner starts a saved scenario
- **THEN** the app uses its settings without asking for them again

#### Scenario: Choose the connection at start
- **WHEN** the owner taps Start Wi-Fi or Start USB on a scenario
- **THEN** that run uses the chosen connection, and the scenario stays the same for both

#### Scenario: Only a folder is chosen
- **WHEN** GPS tagging and splitting are off and the owner chose a folder
- **THEN** unchanged originals are delivered to that folder

#### Scenario: Exact part size
- **WHEN** the owner sets 3.95 GB, with a point or a comma
- **THEN** no part is larger than 3,950,000,000 bytes

#### Scenario: Only parts remain
- **WHEN** removal from the camera and splitting are both on
- **THEN** the scenario and its card warn that long videos stay only as parts

#### Scenario: Unavailable folder
- **WHEN** access to the output folder is gone
- **THEN** the run does not start and the app asks for the folder

### Requirement: Originals and previews
A scenario SHALL choose what it copies: originals, the low-resolution previews that the camera keeps next to videos, or both. Saved scenarios MUST keep copying originals. The file lists SHALL mark each file as an original or a preview and show which original a preview belongs to. A photo or a video without a preview SHALL be copied as an original in every mode except previews alone.

#### Scenario: Both are split
- **WHEN** a scenario copies both and an original is split
- **THEN** its preview is cut at the same moments, and parts with the same number show the same footage

#### Scenario: Preview has no keyframe at a cut
- **WHEN** the preview cannot be cut at a moment where the original is cut
- **THEN** its part starts at the last preview keyframe before that moment, so no footage is missing

#### Scenario: Only previews are copied
- **WHEN** a scenario copies previews alone
- **THEN** nothing is removed from the camera

#### Scenario: Previews stay on the camera
- **WHEN** a scenario copies originals alone, removes them from the camera and keeps previews
- **THEN** a USB run removes the original without its preview, and a Wi-Fi run removes neither, because the camera deletes both together

#### Scenario: Preview was not copied
- **WHEN** a scenario copies both with removal on and this run did not copy and verify the preview
- **THEN** the preview stays on the camera, and over Wi-Fi the original stays with it

### Requirement: Two connections
The app SHALL read recordings through the camera's own Wi-Fi or through storage that Android mounts when the camera is in USB mode. A USB run MUST NOT need Bluetooth or Wi-Fi.

#### Scenario: Camera is not in USB mode
- **WHEN** the owner taps Start USB and no camera storage is mounted
- **THEN** the app explains how to enable USB mode and starts nothing

### Requirement: Plan before transfer
Before copying, the app SHALL list all recordings on the camera and state for each whether it was exported, and show the number of new ones, the size of the selection, the space left under the limit and, apart from the size, the space that processing needs for a while. If not everything fits, it MUST propose the oldest new recordings that fit together and state what remains.

#### Scenario: Everything does not fit
- **WHEN** new recordings need more space than the limit allows
- **THEN** the app proposes a set that fits, including the processing reserve, and shows the remainder

#### Scenario: One recording is too large
- **WHEN** no recording fits
- **THEN** the app shows how much space must be freed

### Requirement: Choice of recordings
The owner SHALL be able to show all, new or exported recordings, to select or clear every shown recording without changing the others, and to change single ones, but MUST NOT be able to start one that does not fit.

#### Scenario: Export again
- **WHEN** the owner selects a recording that was already exported
- **THEN** the app says that it will be saved as a new copy, and copies it

#### Scenario: Nothing is new
- **WHEN** every recording on the camera was exported
- **THEN** the app proposes nothing and still lets the owner select

### Requirement: Verified exports only
A recording SHALL count as exported only through a record written after its complete original was verified on the phone. A file with the same name MUST NOT count. A record MUST match the camera's file by path, exact size and sampled content; otherwise the recording SHALL be offered as new. The record SHALL survive removal of the phone original and apply to both connections.

#### Scenario: Unrelated file with the same name
- **WHEN** the phone holds a file with a recording's name but no export record
- **THEN** the recording is offered as new

#### Scenario: Different recording with the same path and size
- **WHEN** a recording on the other storage has an exported recording's path and size but different content
- **THEN** it is offered as new

#### Scenario: Processed earlier
- **WHEN** a recording was exported over Wi-Fi and its phone original was removed after processing
- **THEN** a USB run does not offer it as new

### Requirement: Move one recording at a time
The app SHALL publish and verify each complete original before it removes that recording from the camera. Any doubt about the copy or the camera entry MUST keep the camera's file. An interrupted transfer SHALL continue without copying completed recordings again.

#### Scenario: Connection lost
- **WHEN** the connection drops during the ninth file
- **THEN** eight originals are kept, the ninth is not removed from the camera and the run can continue

#### Scenario: Storage limit reached
- **WHEN** other apps use the space planned for the run
- **THEN** transfer pauses before crossing the limit and continues after space is freed

### Requirement: Processing during the transfer
Processing of an original SHALL start once that original is completely moved and verified, while the next ones are still copied. Originals SHALL be processed one at a time and MUST NOT stop the transfer unless the storage limit is reached. Processing MUST NOT need the camera.

#### Scenario: Processing is slower than the transfer
- **WHEN** several originals arrive while one is processed
- **THEN** the transfer goes on and the originals wait for their turn

### Requirement: Results of processing
Each original SHALL be tagged with its GPS position if tagging is on and a position is present, cut to the part limit if splitting is on, and written to the output folder. A file that needs none of this SHALL be published directly. The phone original MUST be removed only after all its results are complete and checked.

#### Scenario: Estimate a missing location
- **WHEN** estimation is on, a video or part has no live GPS, and the nearest verified fixes before and after it, also from other recordings of the run, are no farther apart than the scenario's distance
- **THEN** the result gets the place between them for its start time and a metadata note that the place is estimated and how far apart the fixes are, and the summary counts it as estimated

#### Scenario: A missing location cannot be estimated
- **WHEN** one of the two fixes is missing or they are farther apart
- **THEN** the result gets the last position the camera knew, or no location if the recording has none

#### Scenario: The later fix is not on the phone yet
- **WHEN** a video without GPS follows a known fix
- **THEN** it waits while later files are processed, and after a lost connection it waits for the next run

#### Scenario: Processing fails
- **WHEN** a result cannot be written
- **THEN** the original stays on the phone, partial results are removed, the transfer goes on and the owner can retry

#### Scenario: App restarts
- **WHEN** the app is killed during processing
- **THEN** the run resumes from the unfinished original without duplicate results

### Requirement: Copies during a storage scan
The app SHALL wait up to one minute for a running Android storage scan before it finishes a copy, and SHALL delete the camera's file only after it can open the finished copy.

#### Scenario: Export right after a restart
- **WHEN** a copy is complete while Android scans the storage
- **THEN** the app finishes the copy after the scan and can process it

#### Scenario: The scan takes longer than a minute
- **WHEN** Android still scans the storage after one minute
- **THEN** the export stops, the file stays on the camera and the next run finishes the hidden copy without copying it again

#### Scenario: Copy cannot be opened
- **WHEN** the app cannot open the finished copy
- **THEN** the file stays on the camera and the app counts it as not copied

### Requirement: Progress of every file
During a run the app SHALL list every original of the run with its size, the copied or processed share and its state. It SHALL show the transfer speed over the last seconds, how many recordings the camera has and how many are new, and separate totals in files and bytes for the transfer and for processing.

#### Scenario: Files at different stages
- **WHEN** one file is copied while another is processed
- **THEN** each file shows its own progress and state, and the list scrolls to the next file when its copying starts

#### Scenario: Camera stops sending
- **WHEN** the camera sends nothing for five seconds
- **THEN** the shown speed is zero

#### Scenario: Processing has not written anything yet
- **WHEN** the app reads the GPS track or looks for places to cut a file
- **THEN** the file is shown as being prepared, not as 0 % processed

#### Scenario: Files left by an earlier run
- **WHEN** a run starts while originals of an earlier run wait for processing
- **THEN** the list shows them too

### Requirement: Progress of opening the camera
When a Wi-Fi export opens the camera, reading the full list with sizes SHALL be the last step of the same connection progress, with the number of checked and found files, before the selection opens. The app SHALL keep the last and average time of each step of a completed export, and MUST NOT mix the total of an export with that of Files.

#### Scenario: Many files
- **WHEN** the camera has files whose sizes are still being checked
- **THEN** the last step shows how many of them are checked, and the selection opens when the step ends

#### Scenario: Leaving early
- **WHEN** the owner goes back while the list is read
- **THEN** the run continues on the camera card and its selection does not open by itself

### Requirement: Complete file list
Over Wi-Fi the app SHALL read the camera's whole file list before it plans the export, SHALL ask again for a page that the camera did not answer or cut short, and SHALL NOT present a list with known gaps as complete.

#### Scenario: Camera skips an answer
- **WHEN** the camera does not answer a page and answers the next request
- **THEN** the plan contains the files of that page

#### Scenario: List stays incomplete
- **WHEN** the camera keeps leaving a page or a storage unanswered
- **THEN** the plan and the result say that the list is incomplete, and no file is deleted from the camera

### Requirement: Export in My cameras
Files on the card of a saved camera that supports export SHALL offer viewing the files or exporting them. While a run goes on, the card of its camera SHALL show everything that the export screen shows about the run, and SHALL allow to stop it. Without a run it SHALL show at most the result of the last run. A separate card below the cameras SHALL appear only when no saved camera supports export, or for a run whose camera is unknown.

#### Scenario: Run in progress
- **WHEN** the owner opens My cameras during a run
- **THEN** the card shows the progress of the transfer and of processing, speed, remaining time, every file with its state and Stop

#### Scenario: Run ends
- **WHEN** the run ends or is stopped
- **THEN** only the result stays below the export title

#### Scenario: Several cameras
- **WHEN** a run goes on for one of several cameras
- **THEN** only the card of that camera shows it

### Requirement: Recording during an export
When the camera reports a recording during a Wi-Fi run, the app SHALL first connect Remote, if this camera approved it before, and then postpone the transfer. This SHALL also work with the screen off. The next run SHALL continue the interrupted original.

#### Scenario: Shutter pressed during the transfer
- **WHEN** the camera starts to record while originals are transferred
- **THEN** Remote connects and sends the phone's location, the transfer stops, and the result says that it is postponed

#### Scenario: Camera closes its Wi-Fi
- **WHEN** the connection is lost and the camera is enabled for automatic connection
- **THEN** the app tries to connect Remote

#### Scenario: Remote was never approved
- **WHEN** the camera starts to record and Remote never connected to it
- **THEN** the transfer is postponed without an approval request on the camera

### Requirement: History
The app SHALL keep every run that copied or processed files, with its time, scenario, connection, result, duration and transfer speed, and for each file its state, size, copying and processing time, number of parts and kind of location. A run that Android interrupted SHALL be shown as interrupted.

#### Scenario: Run is stopped
- **WHEN** the owner stops a run after two of five files
- **THEN** the history shows the run as stopped, two files as copied and three as left on the camera

### Requirement: Location that Google Photos reads
A location in a result SHALL have no altitude, because Google Photos ignores a video on the phone whose location has one.

#### Scenario: Tagged video on the phone
- **WHEN** the owner opens a tagged video in Google Photos before a backup
- **THEN** its place is on the map
