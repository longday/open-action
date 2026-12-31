# app-updates Specification

## Purpose
Tell the user about a newer published Open Action release and install it on request.

## Requirements

### Requirement: Only outside stores
The app SHALL check for updates only if it was installed through ADB or Android's own package installer. Otherwise it MUST show no update settings and make no update requests.

#### Scenario: Installed from a store
- **WHEN** the installer is a store or is unknown
- **THEN** update settings are hidden and nothing is requested

### Requirement: Owner controls
App settings SHALL have separate switches for checking at the start and for downloading by itself, and a button that checks at any time. Checking is on and downloading is off by default. Downloading by itself MUST use only networks without a data limit.

#### Scenario: Checking is off
- **WHEN** the app starts with checking turned off
- **THEN** it makes no update request

### Requirement: Offer at the start
When the app starts, it SHALL offer to install a downloaded newer version, or to download one that it found. It MUST NOT interrupt Remote, a recording, transfers or streaming. Android asks the owner to confirm every installation.

#### Scenario: Postponed installation
- **WHEN** the owner chooses Later
- **THEN** the next start offers the downloaded version again without another download

### Requirement: Safe packages
The app SHALL keep only a complete package with its own name, a higher version code and its own signature.

#### Scenario: Different signature
- **WHEN** the package is signed with another key
- **THEN** it is deleted and the app explains that it must be reinstalled
