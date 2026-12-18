# Smartphone IMU–OBD Synchronized Vehicle Data Acquisition System

An Android-based data acquisition application designed for synchronized collection of smartphone IMU measurements and vehicle OBD data.

## App Screenshot
<img width="359" height="801" alt="OBD2" src="https://github.com/user-attachments/assets/0739c83e-0881-4735-8520-0c248a2f5675" />


## Data Collection Hardware and Vehicle Speed
<img width="1024" height="708" alt="Freematics ONE" src="https://github.com/user-attachments/assets/6ce70bcb-a456-4560-8649-8f99693076dd" />

- **Recording device** — Android smartphone with USB Host/OTG support.
- **Vehicle adapter** — ELM327-compatible USB OBD-II adapter connected to the vehicle's OBD-II port.
- **Vehicle speed request** — OBD-II Mode `01`, PID `0x0D` (command `010D`).
- **Vehicle speed response** — `41 0D XX`, where `XX` is a hexadecimal byte representing vehicle speed in km/h.
*Data collector screen while waiting for a USB OBD adapter.*

## Features

- Collects accelerometer, gyroscope, magnetometer, and barometer data
- Reads vehicle speed through a USB-connected OBD device
- Records forward and reverse driving direction
- Uses NTP-based time synchronization across multiple smartphones
- Supports scheduled data collection
- Writes sensor data at approximately 50 Hz (20 ms intervals)
- Records GPS data at approximately 1 Hz
- Exports collected data as CSV files

## Collected Data

| Field | Description |
| --- | --- |
| `timestamp` | Synchronized measurement timestamp |
| `obd_speed` | Vehicle speed obtained from OBD |
| `direction` | Driving direction (`1` for forward, `-1` for reverse) |
| `obd_raw` | Raw OBD response |
| `acc_x`, `acc_y`, `acc_z` | Accelerometer measurements |
| `gyro_x`, `gyro_y`, `gyro_z` | Gyroscope measurements |
| `mag_x`, `mag_y`, `mag_z` | Magnetometer measurements |
| `pressure` | Atmospheric pressure |
| `latitude` | GPS latitude |
| `longitude` | GPS longitude |
| `altitude` | GPS altitude |
  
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

- Android smartphone with USB Host/OTG support
- Android Studio
- Compatible USB OBD device
- Vehicle supporting the required OBD commands
- Internet connection for NTP synchronization

## Output

The app saves CSV files in the Android device's Downloads folder. Example filename

```text
AI_DR_OBD2_yyyyMMdd_HHmmss.csv
```

## Research Purpose

This application was developed for research on vehicle dead reckoning in GNSS-denied environments using synchronized smartphone IMU and vehicle OBD measurements.

## Notes

- OBD compatibility may vary depending on the vehicle and adapter.
- Verify USB permissions and OBD communication before formal data collection.
- Confirm time synchronization on every smartphone before starting a multi-device experiment.
