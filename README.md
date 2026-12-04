# Zoom Rooms Integration – Capabilities & Configuration
This document covers Zoom Rooms Aggregator Capabilities and Configuration.

Symphony integrates with Zoom Rooms to provide comprehensive monitoring and control of Zoom Rooms environment. 
Main features are: real-time zoom room health monitoring, device and peripheral tracking, conference status, and settings management across Zoom Rooms environment (account settings and room settings).

## Main use cases
- **Monitor** zoom room health, device metrics, and meeting status
- **Track** individual device details — CPU, battery, connection, selected audio/video peripherals
- **Manage** Zoom Rooms settings at account-wide or per-room level
- **Inventory** keep zoom rooms and associated devices in check

## Prerequisites and where to start
Zoom Rooms Aggregator is communicating with the API on behalf of the Server-to-Server OAuth application, created on https://marketplace.zoom.us/

Required scopes are: 
- dashboard:read:zoomroom:admin -> View a meeting's metrics
- dashboard:read:zoomroom:admin -> View a Zoom Room metrics
- dashboard:read:list_zoomrooms:admin -> View Zoom Room metrics
- zoom_rooms:update:room_settings:admin -> Update a Zoom Room's settings
- zoom_rooms:update:account_settings:admin -> Update Zoom Room account settings
- zoom_rooms:read:room:admin -> View a Zoom Room
- zoom_rooms:read:room_settings:admin -> View a Zoom Room's settings
- zoom_rooms:read:account_settings:admin -> View Zoom Room account settings
- zoom_rooms:read:list_devices:admin -> View Zoom Room devices
- zoom_rooms:read:list_rooms:admin -> View Zoom Rooms
Some scopes can be ommitted, if the functionality is not being used by the aggregator (check the Configuration session for more details)

## Zoom Rooms Connection Configuration
The adapter is hosted by the Symphony cloud monitoring service. Once the Server-to-Server OAuth application is created, add a Zoom Rooms connection there and fill in its form:
the account ID, client ID, client secret and the webhook secret token of the application.

The form is described by the adapter itself, so it is always current: every setting, its default, its bounds and its hint come from `ConnectionSettings.descriptors()`,
the setup steps shown with the form from `META-INF/symphony-dal/cloud-adapters/zoom.yml`. A setting left empty keeps its default; a number below its lower bound is raised to it.

Note: When mentioned request thresholds are reached - this section of the API is not requested anymore. 
When the Dashboard (metrics) API answers 429, the metrics are not retried at once: the cached metrics are kept, and the metrics are requested again on the next refresh, or, for the daily limit, after the Retry-After time (the next 00:00 GMT when Zoom does not send it).

For detailed information on aggregator and its configuration, please refer to our knowledgebase -> https://symphony.knowledgeowl.com/help/zoom-rooms-technical-breakdown

## Available Monitored Data
Zoom Rooms Aggregator monitored data consists of 2 parts: Aggregator extended properties and Device extended properties. 
Aggregator properties is mostly service information - Adapter Metadata (AdapterBuildDate, AdapterVersion, LastMonitoringCycleDuration, MonitoredDevicesTotal, MonitoringCycleInterval), 
but also includes AccountAlertSettings and AccountMeetingSettings sections to adjust ZR settings in.

Aggregated Devices (including Zoom Rooms and Zoom Room Devices, includeRoomDevices property is enabled) provide the following monitoring and control capabilities: 

| Property Type | Description |
|---|---|
| Device metadata | Basic Zoom Room and Zoom Room Device information |
| Room Status | Status information of Zoom Room - bandwidth, controller battery status, controller connection, cpu, scheduling display battery status, peripherals status, PC connection and battery status |
| Room Devices | Room devices (computers/controllers/scheduling displays) summary -> device count, app version, online status |
| Alert and Meeting Settings | Zoom Rooms alert and meeting settings, overrides account level settings set on Aggregator level |
| Metrics | Only if metrics is enabled, since it relies on a limited Metrics API (https://developers.zoom.us/docs/api/rate-limits/) -> peripherals status, uptime, conference status, account details |

## Troubleshooting 
** Login Error **
- Check your Server-to-Server OAuth application configuration, make sure it's active match the requirements
- Make sure Symphony Zoom Rooms Aggregator Device is configured properly - http secure management interface, clientId/clientSecret/accountId are correct 

** API Error **
- Check the API error description
- If it mentions any configuration mismatches, make sure to provide proper values and configuration property data formats (API/OAuth domain, property groups names, timeout limits, etc.)

** Link Error/Ping Timeout ** 
- Make sure your Cloud Connector can reach the configured zoom api hostname
- Check Ping Protocol in Symphony Zoom Rooms Aggregator Device configuration
- Try switching between ICMP/TCP modes, since certain protocols may be unavailable on remote and/or blocked by your proxy settings

If none of the recommended steps help, please enter an SOS ticket at {https://avi-spl.atlassian.net/servicedesk/customer/portals}

## What AI Assistant can do with it: 
- Find Zoom Rooms Aggregated Devices (Zoom Aggregator as Monitoring Proxy)
- Verify Zoom Rooms Aggregator configuration.

Primarily, all devices that have device of type [Infrastructure|Management|Zoom|Zoom] set as Monitoring Proxy, are target Zoom Room devices.

## What AI Assistant cannot do with it: 
- Provision the devices 
