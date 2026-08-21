# Smartphone IMU–OBD Synchronized Vehicle Data Acquisition System

An Android-based data acquisition application designed for synchronized collection of smartphone IMU measurements and vehicle OBD data.

## Features

* Collects accelerometer, gyroscope, magnetometer, and barometer data
* Reads vehicle speed through a USB-connected OBD device
* Records forward and reverse driving direction
* Uses NTP-based time synchronization across multiple smartphones
* Supports scheduled data collection
* Writes sensor data at approximately 50 Hz (20 ms intervals)
* Records GPS data at approximately 1 Hz
* Exports collected data as CSV files

## Collected Data

The generated CSV file contains the following fields:

| Field                        | Description                                     |
| ---------------------------- | ----------------------------------------------- |
| `timestamp`                  | Synchronized measurement timestamp              |
| `obd_speed`                  | Vehicle speed obtained from OBD                 |
| `direction`                  | Driving direction (`1`: forward, `-1`: reverse) |
| `obd_raw`                    | Raw OBD response                                |
| `acc_x`, `acc_y`, `acc_z`    | Accelerometer measurements                      |
| `gyro_x`, `gyro_y`, `gyro_z` | Gyroscope measurements                          |
| `mag_x`, `mag_y`, `mag_z`    | Magnetometer measurements                       |
| `pressure`                   | Atmospheric pressure                            |
| `latitude`                   | GPS latitude                                    |
| `longitude`                  | GPS longitude                                   |
| `altitude`                   | GPS altitude                                    |

## Data Collection Procedure

1. Connect the smartphone to Wi-Fi.
2. Reset and synchronize the device time using NTP.
3. Connect the USB OBD device.
4. Set the scheduled start time.
5. Press **Start**.
6. The application automatically begins recording at the scheduled time.
7. Change the driving-direction setting when switching between forward and reverse driving.
8. Press **Stop** when data collection is complete.

## Requirements

* Android smartphone
* Android Studio
* Smartphone with USB Host/OTG support
* Compatible USB OBD device
* Vehicle supporting the required OBD commands
* Internet connection for NTP synchronization

## Output

Collected data are saved as CSV files in the Android device's download directory.

Example filename:

```text
AI_DR_yyyyMMdd_HHmmss.csv
```

## Research Purpose

This application was developed for research on vehicle dead reckoning in GNSS-denied environments using synchronized smartphone IMU and vehicle OBD measurements.

## Notes

* OBD compatibility may vary depending on the vehicle and adapter.
* Verify USB permissions and OBD communication before formal data collection.
* Confirm time synchronization on every smartphone before starting a multi-device experiment.
