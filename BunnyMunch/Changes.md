# Utopia BunnyMunch - List of Changes

## v1.1 (in development)
### Breaking changes
- **AsyncJsonBunny**'s process functions now require the passed function to return a boolean indicating whether 
  processing may continue.
### New features
- **AsyncJsonBunny**'s buffering functions now support buffering timeouts
### Other changes
- When parsing string values, converts escaped newline and tab characters into their unescaped versions

## v1.0.9 - 15.03.2026
A new build supporting **Flow v2.8**

## v1.0.8 - 01.11.2025
A new build supporting **Flow v2.7**

## v1.0.7 - 26.05.2025
This update enables **JsonBunny** to become the default **JsonParser** (for **Value**s) in **Flow**.
### Other changes
- **JsonBunny**, when initialized, 
  now replaces the **JsonReader** as the default **JsonParser** in **BasicValueCaster** (in **Flow**).

## v1.0.6 - 04.10.2024
A new build with Scala v2.13.14. No other changes.

## v1.0.5 - 28.07.2024
Added support for asynchronous json-parsing.
### New features
- Added **AsyncJsonBunny**, which provides an interface for parsing and processing json values asynchronously either 
  from an input stream or from a file.
### Other changes
- Updated the underlying [jawn](https://github.com/typelevel/jawn) library to v1.6.0

## v1.0.4 - 22.01.2024
Scala version updated.
### Other changes
- Scala version updated to 2.13.12

## v1.0.3 - 02.02.2023
This update supports the changes introduced in **Flow** v2.0.

## v1.0.2 - 18.08.2022
Rebuild required after **Flow** v1.16

## v1.0.1 - 27.01.2022
Scala version update
### Scala
This module now uses Scala v2.13.7

## v1.0 - 30.8.2020
Initial release
