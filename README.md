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
How many requests run at once is not a connection setting (the former "Parallel room requests" is gone): the adapter runs its room requests on the service's work pool
and sends them through the service's HTTP client, both sized by the service.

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
The errors of the last poll are on the connection's status and in the aggregator's `Errors` group.

** LoginError **
- Check your Server-to-Server OAuth application: it must be active and have the scopes listed above
- Check the connection's account ID, client ID and client secret

** ZoomApiUnreachable **
- The service cannot reach the Zoom API host or the Zoom OAuth host of the connection: check both hosts in the connection form and the network between the service and Zoom

** ZoomRoomsListRetrievalError, ZoomRoomsMetricsRetrievalError, AccountSettingsRetrievalError, an error keyed by a room id **
- Read the error text: it is Zoom's own answer
- A missing scope, a location or a room type Zoom does not know, and a spent Dashboard API limit are the usual causes

If none of the recommended steps help, please enter an SOS ticket at {https://avi-spl.atlassian.net/servicedesk/customer/portals}

## What AI Assistant can do with it: 
- Find Zoom Rooms Aggregated Devices (Zoom Aggregator as Monitoring Proxy)
- Verify Zoom Rooms Aggregator configuration.

Primarily, all devices that have device of type [Infrastructure|Management|Zoom|Zoom] set as Monitoring Proxy, are target Zoom Room devices.

## What AI Assistant cannot do with it: 
- Provision the devices 
