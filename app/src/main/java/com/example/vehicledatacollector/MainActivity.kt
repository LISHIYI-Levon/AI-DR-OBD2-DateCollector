package com.example.vehicledatacollector

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaScannerConnection
import android.os.Bundle
import android.os.Environment
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.vehicledatacollector.ui.theme.VehicleDataCollectorTheme
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.File
import java.io.FileWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread


data class NtpResult(
    val offsetMs: Long,
    val roundTripMs: Long
)


class MainActivity : ComponentActivity(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var usbManager: UsbManager
    private lateinit var locationManager: LocationManager

    private var accelerometer: Sensor? = null
    private var gyroscope: Sensor? = null
    private var magnetometer: Sensor? = null
    private var pressureSensor: Sensor? = null

    private var isRecording by mutableStateOf(false)
    private var fileStatus by mutableStateOf("File: -")
    private var obdStatus by mutableStateOf("OBD: Not Connected")

    private var csvWriter: FileWriter? = null
    private var currentFile: File? = null
    private var recordingExecutor: ScheduledExecutorService? = null

    private var timestampText by mutableStateOf("-")
    private var ntpStatus by mutableStateOf("NTP: Not Synced")
    private var scheduleTimeInput by mutableStateOf("")
    private var scheduleStatus by mutableStateOf("Schedule: -")
    private var currentSyncedTimeText by mutableStateOf("Current Time: -")

    @Volatile
    private var ntpOffsetMs: Long = 0L

    @Volatile
    private var isNtpSynced: Boolean = false

    @Volatile
    private var ntpRoundTripMs: Long = -1L

    private var scheduledStartTimer: Timer? = null
    private var clockTimer: Timer? = null

    private val ntpHost = "time.google.com"

    private var accX by mutableStateOf("-")
    private var accY by mutableStateOf("-")
    private var accZ by mutableStateOf("-")

    private var gyroX by mutableStateOf("-")
    private var gyroY by mutableStateOf("-")
    private var gyroZ by mutableStateOf("-")

    private var magX by mutableStateOf("-")
    private var magY by mutableStateOf("-")
    private var magZ by mutableStateOf("-")

    private var pressure by mutableStateOf("-")

    private var obdSpeed by mutableStateOf("-")
    private var obdRaw by mutableStateOf("-")
    private var usbPermissionDebug by mutableStateOf("USB Debug: -")

    private var directionUi by mutableIntStateOf(1)

    @Volatile
    private var latestDirection = 1

    @Volatile
    private var latestObdSpeed = ""

    @Volatile
    private var latestObdRaw = ""

    private val obdLineBuffer = StringBuilder()

    @Volatile
    private var waitingForSpeedValue = false

    private var latitude by mutableStateOf("-")
    private var longitude by mutableStateOf("-")
    private var altitude by mutableStateOf("-")

    private var gpsLat = ""
    private var gpsLon = ""
    private var gpsAlt = ""

    private var sampleCount = 0
    private var recordingStartMs: Long = 0L

    /*
     * USB / OBD state
     *
     * IMPORTANT:
     * obdRunning means an OBD connection process / reader is currently active.
     * Any failed connection path must restore it to false.
     */
    @Volatile
    private var obdRunning = false

    @Volatile
    private var obdPort: UsbSerialPort? = null

    @Volatile
    private var obdConnection: UsbDeviceConnection? = null

    private var locationListener: LocationListener? = null

    private val ACTION_USB_PERMISSION =
        "com.example.vehicledatacollector.USB_PERMISSION"

    @Volatile
    private var pendingDriver: UsbSerialDriver? = null


    // ============================================================
    // USB PERMISSION RECEIVER
    // ============================================================

    private val usbPermissionReceiver = object : BroadcastReceiver() {

        override fun onReceive(context: Context?, intent: Intent?) {

            if (intent?.action != ACTION_USB_PERMISSION) {
                return
            }

            @Suppress("DEPRECATION")
            val resultDevice =
                intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)

            val broadcastGranted =
                intent.getBooleanExtra(
                    UsbManager.EXTRA_PERMISSION_GRANTED,
                    false
                )

            val originalDriver = pendingDriver
            val targetDevice = resultDevice ?: originalDriver?.device

            val hasPermissionNow =
                targetDevice?.let { usbManager.hasPermission(it) } ?: false

            val deviceStillPresent =
                targetDevice?.let { target ->
                    usbManager.deviceList.values.any { current ->
                        current.deviceId == target.deviceId ||
                                (
                                        current.vendorId == target.vendorId &&
                                                current.productId == target.productId &&
                                                current.deviceName == target.deviceName
                                        )
                    }
                } ?: false

            runOnUiThread {
                usbPermissionDebug =
                    "USB Debug: result=$broadcastGranted " +
                            "hasPermission=$hasPermissionNow " +
                            "present=$deviceStillPresent " +
                            "VID=${targetDevice?.vendorId ?: -1} " +
                            "PID=${targetDevice?.productId ?: -1} " +
                            "ID=${targetDevice?.deviceId ?: -1}"
            }

            /*
             * usbManager.hasPermission() is the authoritative state.
             * Some devices/firmware combinations can deliver a confusing
             * permission-result broadcast during rapid USB re-enumeration.
             * If Android says permission is currently held, proceed even if
             * the boolean extra was false.
             */
            val permissionAvailable =
                broadcastGranted || hasPermissionNow

            if (permissionAvailable) {

                val currentDriver =
                    findCurrentDriverForDevice(targetDevice)
                        ?: originalDriver?.takeIf {
                            usbManager.hasPermission(it.device) &&
                                    usbManager.deviceList.values.any { d ->
                                        d.deviceId == it.device.deviceId
                                    }
                        }

                pendingDriver = null

                if (currentDriver != null) {

                    obdRunning = true

                    runOnUiThread {
                        obdStatus = "OBD: USB Permission Granted"
                    }

                    openObdPort(currentDriver)

                } else {

                    obdRunning = false
                    clearObdData()

                    runOnUiThread {
                        obdStatus = "OBD: Permission Granted, USB Re-enumerated"
                    }

                    /*
                     * Device may have been re-enumerated while the permission
                     * dialog was open. Re-scan once after Android settles.
                     */
                    thread {
                        try {
                            Thread.sleep(500)
                        } catch (_: Exception) {
                        }
                        startObdSpeedReader()
                    }
                }

            } else {

                pendingDriver = null
                obdRunning = false
                clearObdData()

                runOnUiThread {
                    obdStatus =
                        if (deviceStillPresent) {
                            "OBD: USB Permission Denied"
                        } else {
                            "OBD: Permission Failed - USB Disconnected"
                        }
                }

                /*
                 * One delayed verification distinguishes a real denial from
                 * a device that re-enumerated while the dialog was open.
                 * This does NOT loop or repeatedly show permission dialogs.
                 */
                thread {
                    try {
                        Thread.sleep(500)
                    } catch (_: Exception) {
                    }

                    val currentDrivers =
                        UsbSerialProber
                            .getDefaultProber()
                            .findAllDrivers(usbManager)

                    val currentDriver =
                        currentDrivers.firstOrNull { driver ->
                            targetDevice == null ||
                                    (
                                            driver.device.vendorId == targetDevice.vendorId &&
                                                    driver.device.productId == targetDevice.productId
                                            )
                        }

                    if (
                        currentDriver != null &&
                        usbManager.hasPermission(currentDriver.device)
                    ) {

                        obdRunning = true

                        runOnUiThread {
                            usbPermissionDebug =
                                "USB Debug: delayed hasPermission=true " +
                                        "VID=${currentDriver.device.vendorId} " +
                                        "PID=${currentDriver.device.productId} " +
                                        "ID=${currentDriver.device.deviceId}"
                            obdStatus = "OBD: Permission Confirmed After Delay"
                        }

                        openObdPort(currentDriver)
                    }
                }
            }
        }
    }


    private fun findCurrentDriverForDevice(
        device: UsbDevice?
    ): UsbSerialDriver? {

        val drivers =
            UsbSerialProber
                .getDefaultProber()
                .findAllDrivers(usbManager)

        if (drivers.isEmpty()) {
            return null
        }

        if (device == null) {
            return drivers.firstOrNull()
        }

        return drivers.firstOrNull { driver ->
            driver.device.deviceId == device.deviceId ||
                    (
                            driver.device.vendorId == device.vendorId &&
                                    driver.device.productId == device.productId &&
                                    driver.device.deviceName == device.deviceName
                            )
        } ?: drivers.firstOrNull { driver ->
            driver.device.vendorId == device.vendorId &&
                    driver.device.productId == device.productId
        }
    }


    // ============================================================
    // USB ATTACH / DETACH RECEIVER
    // ============================================================

    private val usbAttachDetachReceiver = object : BroadcastReceiver() {

        override fun onReceive(context: Context?, intent: Intent?) {

            when (intent?.action) {

                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {

                    runOnUiThread {
                        obdStatus = "OBD: USB Attached"
                    }

                    /*
                     * If there is no active reader, try connecting.
                     *
                     * Small delay gives Android time to finish
                     * enumerating the USB device.
                     */
                    thread {

                        try {
                            Thread.sleep(300)
                        } catch (_: Exception) {
                        }

                        if (!obdRunning) {
                            startObdSpeedReader()
                        }
                    }
                }


                UsbManager.ACTION_USB_DEVICE_DETACHED -> {

                    /*
                     * Stop the OBD loop immediately.
                     */
                    obdRunning = false
                    pendingDriver = null

                    /*
                     * Never continue writing the last valid
                     * OBD speed after USB has disconnected.
                     */
                    clearObdData()

                    /*
                     * Close USB resources.
                     */
                    closeObdPort()

                    runOnUiThread {
                        obdStatus = "OBD: USB Detached"
                    }
                }
            }
        }
    }


    // ============================================================
    // LOCATION PERMISSION
    // ============================================================

    private val locationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { permissions ->

            val fineGranted =
                permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true

            val coarseGranted =
                permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true

            if (fineGranted || coarseGranted) {

                latitude = "-"
                longitude = "-"
                altitude = "-"

                startGpsUpdates()

            } else {

                latitude = "No Permission"
                longitude = "No Permission"
                altitude = "No Permission"
            }
        }


    // ============================================================
    // ON CREATE
    // ============================================================

    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)

        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )

        enableEdgeToEdge()

        sensorManager =
            getSystemService(Context.SENSOR_SERVICE) as SensorManager

        usbManager =
            getSystemService(Context.USB_SERVICE) as UsbManager

        locationManager =
            getSystemService(Context.LOCATION_SERVICE) as LocationManager


        // --------------------------------------------------------
        // Register USB permission receiver
        // --------------------------------------------------------

        ContextCompat.registerReceiver(
            this,
            usbPermissionReceiver,
            IntentFilter(ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )


        // --------------------------------------------------------
        // Register USB attach / detach receiver
        // --------------------------------------------------------

        val usbAttachDetachFilter =
            IntentFilter().apply {

                addAction(
                    UsbManager.ACTION_USB_DEVICE_ATTACHED
                )

                addAction(
                    UsbManager.ACTION_USB_DEVICE_DETACHED
                )
            }

        ContextCompat.registerReceiver(
            this,
            usbAttachDetachReceiver,
            usbAttachDetachFilter,
            ContextCompat.RECEIVER_EXPORTED
        )


        // --------------------------------------------------------
        // Sensors
        // --------------------------------------------------------

        accelerometer =
            sensorManager.getDefaultSensor(
                Sensor.TYPE_ACCELEROMETER
            )

        gyroscope =
            sensorManager.getDefaultSensor(
                Sensor.TYPE_GYROSCOPE
            )

        magnetometer =
            sensorManager.getDefaultSensor(
                Sensor.TYPE_MAGNETIC_FIELD
            )

        pressureSensor =
            sensorManager.getDefaultSensor(
                Sensor.TYPE_PRESSURE
            )


        requestLocationPermissionIfNeeded()


        setContent {

            VehicleDataCollectorTheme {

                DataCollectorScreen()
            }
        }


        startCurrentTimeClock()

        syncNtpTime()

        startLiveDataSources()
    }


    // ============================================================
    // LIVE DATA SOURCES
    // ============================================================

    private fun startLiveDataSources() {

        startImuSensors()

        startGpsUpdates()

        startObdSpeedReader()
    }


    // ============================================================
    // IMU
    // ============================================================

    private fun startImuSensors() {

        val samplingPeriodUs = 20000
        // 20 ms = 50 Hz

        accelerometer?.also {

            sensorManager.registerListener(
                this,
                it,
                samplingPeriodUs
            )
        }


        gyroscope?.also {

            sensorManager.registerListener(
                this,
                it,
                samplingPeriodUs
            )
        }


        magnetometer?.also {

            sensorManager.registerListener(
                this,
                it,
                samplingPeriodUs
            )
        }


        pressureSensor?.also {

            sensorManager.registerListener(
                this,
                it,
                samplingPeriodUs
            )
        }
    }


    // ============================================================
    // LOCATION PERMISSION
    // ============================================================

    private fun requestLocationPermissionIfNeeded() {

        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {

            locationPermissionLauncher.launch(

                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }


    // ============================================================
    // NTP
    // ============================================================

    private fun syncNtpTime() {

        runOnUiThread {

            isNtpSynced = false

            ntpOffsetMs = 0L

            ntpRoundTripMs = -1L

            ntpStatus =
                "NTP: Syncing... ($ntpHost)"

            currentSyncedTimeText =
                "Current Time: syncing..."
        }


        thread {

            try {

                val result =
                    requestNtpResult(ntpHost)


                if (result != null) {

                    ntpOffsetMs =
                        result.offsetMs

                    ntpRoundTripMs =
                        result.roundTripMs

                    isNtpSynced = true


                    runOnUiThread {

                        ntpStatus =
                            "NTP: Synced"

                        currentSyncedTimeText =
                            "Current Time: ${getCurrentTime()}"
                    }

                } else {

                    isNtpSynced = false

                    ntpOffsetMs = 0L

                    ntpRoundTripMs = -1L


                    runOnUiThread {

                        ntpStatus =
                            "NTP: Failed. Check WiFi / hotspot / mobile data."

                        currentSyncedTimeText =
                            "Current Time: phone time only"
                    }
                }

            } catch (e: Exception) {

                isNtpSynced = false

                ntpOffsetMs = 0L

                ntpRoundTripMs = -1L


                runOnUiThread {

                    ntpStatus =
                        "NTP Error: ${e.message}. Check network."

                    currentSyncedTimeText =
                        "Current Time: phone time only"
                }
            }
        }
    }


    private fun startCurrentTimeClock() {

        clockTimer?.cancel()

        clockTimer = Timer()

        clockTimer?.scheduleAtFixedRate(

            object : TimerTask() {

                override fun run() {

                    runOnUiThread {

                        if (isNtpSynced) {

                            currentSyncedTimeText =
                                "Current Time: ${getCurrentTime()}"
                        }
                    }
                }
            },

            0,

            200
        )
    }


    private fun requestNtpResult(
        host: String
    ): NtpResult? {

        var socket: DatagramSocket? = null

        return try {

            val buffer =
                ByteArray(48)

            buffer[0] =
                0x1B.toByte()


            val address =
                InetAddress.getByName(host)

            val packet =
                DatagramPacket(
                    buffer,
                    buffer.size,
                    address,
                    123
                )


            socket =
                DatagramSocket()

            socket.soTimeout =
                3000


            val t1 =
                System.currentTimeMillis()

            socket.send(packet)


            val response =
                DatagramPacket(
                    buffer,
                    buffer.size
                )

            socket.receive(response)

            val t4 =
                System.currentTimeMillis()


            val t2 =
                readNtpTimestampMs(
                    buffer,
                    32
                )

            val t3 =
                readNtpTimestampMs(
                    buffer,
                    40
                )


            val roundTripMs =
                (t4 - t1) -
                        (t3 - t2)


            val offsetMs =
                (
                        (t2 - t1) +
                                (t3 - t4)
                        ) / 2L


            NtpResult(
                offsetMs = offsetMs,
                roundTripMs = roundTripMs
            )

        } catch (_: Exception) {

            null

        } finally {

            socket?.close()
        }
    }


    private fun readNtpTimestampMs(
        buffer: ByteArray,
        offset: Int
    ): Long {

        val seconds =
            readUnsigned32(
                buffer,
                offset
            )

        val fraction =
            readUnsigned32(
                buffer,
                offset + 4
            )


        val ntpEpochOffset =
            2208988800L


        return (
                (seconds - ntpEpochOffset) *
                        1000L
                ) +
                (
                        (fraction * 1000L) /
                                0x100000000L
                        )
    }


    private fun readUnsigned32(
        buffer: ByteArray,
        offset: Int
    ): Long {

        return (
                (buffer[offset].toLong() and 0xffL)
                        shl 24
                ) or
                (
                        (buffer[offset + 1].toLong() and 0xffL)
                                shl 16
                        ) or
                (
                        (buffer[offset + 2].toLong() and 0xffL)
                                shl 8
                        ) or
                (
                        buffer[offset + 3].toLong() and 0xffL
                        )
    }


    // ============================================================
    // SCHEDULE RECORDING
    // ============================================================

    private fun prepareScheduledRecording() {

        if (isRecording) {
            return
        }


        scheduledStartTimer?.cancel()

        scheduledStartTimer = null


        if (!isNtpSynced) {

            scheduleStatus =
                "Schedule Error: NTP not synced. Connect network and tap RESYNC."

            return
        }


        val input =
            scheduleTimeInput.trim()


        if (input.isEmpty()) {

            scheduleStatus =
                "Schedule: Start now"

            startRecording(
                getSyncedNowMs()
            )

            return
        }


        val startAtMs =
            parseScheduleTimeMs(input)


        if (startAtMs == null) {

            scheduleStatus =
                "Schedule Error: use HH:mm"

            return
        }


        val delayMs =
            startAtMs -
                    getSyncedNowMs()


        if (delayMs <= 0L) {

            scheduleStatus =
                "Schedule Error: time already passed"

            return
        }


        scheduleStatus =
            "Schedule: waiting until ${formatSyncedTime(startAtMs)}"


        scheduledStartTimer =
            Timer()


        scheduledStartTimer?.schedule(

            object : TimerTask() {

                override fun run() {

                    runOnUiThread {

                        scheduleStatus =
                            "Schedule: started at ${formatSyncedTime(startAtMs)}"

                        startRecording(
                            startAtMs
                        )
                    }
                }
            },

            delayMs
        )
    }


    private fun parseScheduleTimeMs(
        input: String
    ): Long? {

        return try {

            if (input.contains("-")) {

                val formatter =
                    SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss",
                        Locale.getDefault()
                    )

                formatter.isLenient =
                    false

                formatter.parse(input)?.time

            } else {

                val parts =
                    input.split(":")


                val hour: Int
                val minute: Int
                val second: Int


                if (parts.size == 2) {

                    hour =
                        parts[0].toInt()

                    minute =
                        parts[1].toInt()

                    second =
                        0

                } else if (parts.size == 3) {

                    hour =
                        parts[0].toInt()

                    minute =
                        parts[1].toInt()

                    second =
                        parts[2].toInt()

                } else {

                    return null
                }


                if (
                    hour !in 0..23 ||
                    minute !in 0..59 ||
                    second !in 0..59
                ) {

                    return null
                }


                val calendar =
                    Calendar.getInstance()


                calendar.timeInMillis =
                    getSyncedNowMs()


                calendar.set(
                    Calendar.HOUR_OF_DAY,
                    hour
                )

                calendar.set(
                    Calendar.MINUTE,
                    minute
                )

                calendar.set(
                    Calendar.SECOND,
                    second
                )

                calendar.set(
                    Calendar.MILLISECOND,
                    0
                )


                calendar.timeInMillis
            }

        } catch (_: Exception) {

            null
        }
    }


    private fun startRecording(
        startAtMs: Long = getSyncedNowMs()
    ) {

        if (isRecording) {
            return
        }

        latestDirection = 1
        directionUi = 1

        createCsvFile()

        isRecording = true

        sampleCount = 0

        recordingStartMs =
            startAtMs

        scheduleStatus =
            "Schedule: recording"


        recordingExecutor =
            Executors.newSingleThreadScheduledExecutor()


        recordingExecutor?.scheduleAtFixedRate(

            {

                if (isRecording) {

                    val scheduledTimeMs =
                        recordingStartMs +
                                sampleCount * 20L


                    val scheduledTime =
                        formatSyncedTime(
                            scheduledTimeMs
                        )


                    runOnUiThread {

                        timestampText =
                            scheduledTime
                    }


                    writeCsvLine(
                        scheduledTime
                    )
                }
            },

            0,

            20,

            TimeUnit.MILLISECONDS
        )
    }


    private fun stopRecording() {

        if (!isRecording) {
            return
        }


        isRecording = false


        scheduledStartTimer?.cancel()

        scheduledStartTimer =
            null


        recordingExecutor?.shutdownNow()

        recordingExecutor =
            null


        csvWriter?.flush()

        csvWriter?.close()

        csvWriter =
            null


        currentFile?.let { file ->

            MediaScannerConnection.scanFile(

                this,

                arrayOf(
                    file.absolutePath
                ),

                arrayOf(
                    "text/csv"
                ),

                null
            )
        }


        fileStatus =
            "Saved: ${currentFile?.absolutePath ?: "-"}"


        scheduleStatus =
            "Schedule: -"


        timestampText =
            "-"


        sampleCount =
            0
    }


    // ============================================================
    // GPS
    // ============================================================

    private fun startGpsUpdates() {

        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {

            latitude =
                "No Permission"

            longitude =
                "No Permission"

            altitude =
                "No Permission"


            requestLocationPermissionIfNeeded()

            return
        }


        if (locationListener != null) {
            return
        }


        locationListener =
            object : LocationListener {

                override fun onLocationChanged(
                    location: Location
                ) {

                    latitude =
                        "%.8f".format(
                            location.latitude
                        )

                    longitude =
                        "%.8f".format(
                            location.longitude
                        )

                    altitude =
                        "%.3f".format(
                            location.altitude
                        )


                    gpsLat =
                        latitude

                    gpsLon =
                        longitude

                    gpsAlt =
                        altitude
                }
            }


        locationManager.requestLocationUpdates(

            LocationManager.GPS_PROVIDER,

            1000L,

            0f,

            locationListener as LocationListener
        )
    }


    private fun stopGpsUpdates() {

        try {

            locationListener?.let {

                locationManager.removeUpdates(
                    it
                )
            }

        } catch (_: Exception) {
        }


        locationListener =
            null
    }


    // ============================================================
    // OBD
    // ============================================================

    private fun startObdSpeedReader() {

        /*
         * Prevent duplicate connection / reader threads.
         */
        if (obdRunning) {
            return
        }


        obdRunning = true


        runOnUiThread {
            obdStatus =
                "OBD: Searching USB"
        }


        thread {

            try {

                val deviceList =
                    usbManager.deviceList


                // ------------------------------------------------
                // No USB device
                // ------------------------------------------------

                if (deviceList.isEmpty()) {

                    obdRunning =
                        false

                    clearObdData()


                    runOnUiThread {

                        obdStatus =
                            "OBD: No USB Device"
                    }

                    return@thread
                }


                // ------------------------------------------------
                // Search USB serial drivers
                // ------------------------------------------------

                val drivers =
                    UsbSerialProber
                        .getDefaultProber()
                        .findAllDrivers(
                            usbManager
                        )


                if (drivers.isEmpty()) {

                    obdRunning =
                        false

                    clearObdData()


                    runOnUiThread {

                        obdStatus =
                            "OBD: USB Found, No Serial Driver"
                    }

                    return@thread
                }


                /*
                 * Current setup uses one OBD USB serial device.
                 *
                 * We intentionally keep the original behavior of
                 * using the first supported serial driver because
                 * the exact Freematics VID/PID was not provided.
                 *
                 * If multiple USB serial devices are connected in
                 * the future, change this to VID/PID filtering.
                 */
                val driver =
                    drivers.first()


                val device =
                    driver.device


                runOnUiThread {

                    obdStatus =
                        "OBD: USB Found " +
                                "VID=${device.vendorId} " +
                                "PID=${device.productId}"
                }


                // ------------------------------------------------
                // USB permission
                // ------------------------------------------------

                if (
                    !usbManager.hasPermission(
                        device
                    )
                ) {

                    pendingDriver =
                        driver


                    val permissionIntent =
                        PendingIntent.getBroadcast(

                            this,

                            0,

                            Intent(
                                ACTION_USB_PERMISSION
                            ).setPackage(
                                packageName
                            ),

                            PendingIntent.FLAG_UPDATE_CURRENT or
                                    PendingIntent.FLAG_IMMUTABLE
                        )


                    usbManager.requestPermission(

                        device,

                        permissionIntent
                    )


                    runOnUiThread {

                        obdStatus =
                            "OBD: Requesting USB Permission"
                    }


                    /*
                     * IMPORTANT:
                     *
                     * Do NOT set obdRunning=false here.
                     * The permission receiver will continue
                     * the connection if permission is granted.
                     */
                    return@thread
                }


                // ------------------------------------------------
                // Permission already available
                // ------------------------------------------------

                pendingDriver =
                    null


                openObdPort(
                    driver
                )


            } catch (e: Exception) {

                obdRunning =
                    false

                pendingDriver =
                    null

                clearObdData()


                runOnUiThread {

                    obdStatus =
                        "OBD Search Error: ${e.message}"
                }
            }
        }
    }


    private fun openObdPort(
        driver: UsbSerialDriver
    ) {

        thread {

            var localConnection:
                    UsbDeviceConnection? = null

            var localPort:
                    UsbSerialPort? = null


            try {

                /*
                 * The USB may have disappeared between scanning
                 * and opening.
                 */
                if (
                    !usbManager.deviceList.containsValue(
                        driver.device
                    )
                ) {

                    obdRunning =
                        false

                    clearObdData()


                    runOnUiThread {

                        obdStatus =
                            "OBD: USB Disappeared Before Open"
                    }

                    return@thread
                }


                /*
                 * Permission may also have disappeared if the
                 * device was re-enumerated.
                 */
                if (
                    !usbManager.hasPermission(
                        driver.device
                    )
                ) {

                    obdRunning =
                        false

                    clearObdData()


                    runOnUiThread {

                        obdStatus =
                            "OBD: USB Permission Lost"
                    }

                    return@thread
                }


                // ------------------------------------------------
                // Open USB device
                // ------------------------------------------------

                localConnection =
                    usbManager.openDevice(
                        driver.device
                    )


                if (localConnection == null) {

                    obdRunning =
                        false

                    clearObdData()


                    runOnUiThread {

                        obdStatus =
                            "OBD: Open Device Failed"
                    }

                    return@thread
                }


                obdConnection =
                    localConnection


                // ------------------------------------------------
                // Open serial port
                // ------------------------------------------------

                if (driver.ports.isEmpty()) {

                    obdRunning =
                        false

                    clearObdData()


                    try {
                        localConnection.close()
                    } catch (_: Exception) {
                    }


                    obdConnection =
                        null


                    runOnUiThread {

                        obdStatus =
                            "OBD: No Serial Port"
                    }

                    return@thread
                }


                localPort =
                    driver.ports[0]


                obdPort =
                    localPort


                localPort.open(
                    localConnection
                )


                localPort.setParameters(

                    115200,

                    8,

                    UsbSerialPort.STOPBITS_1,

                    UsbSerialPort.PARITY_NONE
                )


                runOnUiThread {

                    obdStatus =
                        "OBD: Connected"
                }


                val buffer =
                    ByteArray(1024)


                /*
                 * Give Freematics / serial device a moment after
                 * opening, then clear any startup output.
                 */
                try {

                    Thread.sleep(
                        1000
                    )

                    localPort.read(
                        buffer,
                        200
                    )

                } catch (_: Exception) {
                }


                // ------------------------------------------------
                // Main OBD read loop
                // ------------------------------------------------

                while (obdRunning) {

                    sendObdCommand(
                        localPort,
                        "010D"
                    )


                    val startTime =
                        System.currentTimeMillis()


                    while (
                        System.currentTimeMillis() -
                        startTime < 180 &&
                        obdRunning
                    ) {

                        val len =
                            localPort.read(
                                buffer,
                                50
                            )


                        if (len > 0) {

                            val text =
                                String(
                                    buffer,
                                    0,
                                    len
                                )


                            processObdIncomingText(
                                text
                            )
                        }
                    }


                    if (obdRunning) {

                        Thread.sleep(
                            20
                        )
                    }
                }


            } catch (e: Exception) {

                /*
                 * USB read/write failure, physical disconnect,
                 * serial error, etc.
                 */
                obdRunning =
                    false

                pendingDriver =
                    null

                clearObdData()


                runOnUiThread {

                    obdStatus =
                        "OBD Disconnected: ${e.message ?: "USB error"}"
                }


            } finally {

                /*
                 * Always close both port and USB connection.
                 */

                try {

                    localPort?.close()

                } catch (_: Exception) {
                }


                try {

                    localConnection?.close()

                } catch (_: Exception) {
                }


                /*
                 * Only clear the shared references if these are
                 * still the active objects.
                 */

                if (
                    obdPort === localPort
                ) {

                    obdPort =
                        null
                }


                if (
                    obdConnection === localConnection
                ) {

                    obdConnection =
                        null
                }
            }
        }
    }


    private fun sendObdCommand(
        port: UsbSerialPort,
        command: String
    ) {

        val data =
            (command + "\r")
                .toByteArray()


        port.write(
            data,
            1000
        )
    }


    private fun retryUsbConnection() {

        obdRunning = false
        pendingDriver = null

        closeObdPort()
        clearObdData()

        runOnUiThread {
            obdStatus = "OBD: Manual USB Retry"
            usbPermissionDebug = "USB Debug: retry requested"
        }

        thread {
            try {
                Thread.sleep(300)
            } catch (_: Exception) {
            }

            startObdSpeedReader()
        }
    }


    // ============================================================
    // OBD PARSER
    // ============================================================

    private fun processObdIncomingText(
        text: String
    ) {

        val normalized =
            text.replace(
                "\r",
                "\n"
            )


        latestObdRaw =
            normalized.trim()


        runOnUiThread {

            obdRaw =
                normalized
                    .replace(
                        "\n",
                        " "
                    )
                    .trim()
        }


        synchronized(
            obdLineBuffer
        ) {

            obdLineBuffer.append(
                normalized
            )


            while (true) {

                val index =
                    obdLineBuffer.indexOf(
                        "\n"
                    )


                if (index < 0) {
                    break
                }


                val line =
                    obdLineBuffer
                        .substring(
                            0,
                            index
                        )
                        .trim()


                obdLineBuffer.delete(
                    0,
                    index + 1
                )


                processObdLine(
                    line
                )
            }
        }
    }


    private fun processObdLine(
        line: String
    ) {

        if (line.isEmpty()) {
            return
        }


        /*
         * Freematics may echo the command first.
         */
        if (line == "010D") {

            waitingForSpeedValue =
                true

            return
        }


        /*
         * Ignore Freematics status lines.
         */
        if (
            line.startsWith("FW:") ||
            line.startsWith("MEMS:") ||
            line.startsWith("OBD:") ||
            line.startsWith("GPS:") ||
            line.startsWith("SD:") ||
            line.startsWith("ERROR") ||
            line.startsWith("Reconnect")
        ) {

            return
        }


        /*
         * Freematics response style:
         *
         * 010D
         * 32
         *
         * where the following integer is vehicle speed.
         */
        if (waitingForSpeedValue) {

            val match =
                Regex(
                    "^\\d{1,3}$"
                ).find(
                    line
                )


            if (match != null) {

                val speed =
                    line.toInt()


                if (speed in 0..250) {

                    latestObdSpeed =
                        speed.toString()


                    runOnUiThread {

                        obdSpeed =
                            speed.toString()
                    }
                }
            }


            waitingForSpeedValue =
                false

            return
        }


        /*
         * Standard ELM327 response:
         *
         * 41 0D XX
         */
        val elmSpeed =
            Regex(
                "41\\s*0D\\s*([0-9A-Fa-f]{2})"
            ).find(
                line
            )


        if (elmSpeed != null) {

            val speed =
                elmSpeed
                    .groupValues[1]
                    .toInt(16)


            if (speed in 0..250) {

                latestObdSpeed =
                    speed.toString()


                runOnUiThread {

                    obdSpeed =
                        speed.toString()
                }
            }
        }
    }


    // ============================================================
    // CLEAR OBD DATA
    // ============================================================

    private fun clearObdData() {

        latestObdSpeed =
            ""

        latestObdRaw =
            ""

        waitingForSpeedValue =
            false


        synchronized(
            obdLineBuffer
        ) {

            obdLineBuffer.setLength(
                0
            )
        }


        runOnUiThread {

            obdSpeed =
                "-"

            obdRaw =
                "-"
        }
    }


    // ============================================================
    // CLOSE OBD
    // ============================================================

    private fun closeObdPort() {

        try {

            obdPort?.close()

        } catch (_: Exception) {
        }


        obdPort =
            null


        try {

            obdConnection?.close()

        } catch (_: Exception) {
        }


        obdConnection =
            null
    }


    // ============================================================
    // CSV
    // ============================================================

    private fun createCsvFile() {

        val fileNameTime =
            SimpleDateFormat(
                "yyyyMMdd_HHmmss",
                Locale.getDefault()
            ).format(
                Date(
                    getSyncedNowMs()
                )
            )


        val fileName =
            "AI_DR_OBD2_$fileNameTime.csv"


        val dir =
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )


        if (!dir.exists()) {

            dir.mkdirs()
        }


        currentFile =
            File(
                dir,
                fileName
            )


        csvWriter =
            FileWriter(
                currentFile
            )


        csvWriter?.append(

            "timestamp,obd_speed,direction,obd_raw," +
                    "acc_x,acc_y,acc_z," +
                    "gyro_x,gyro_y,gyro_z," +
                    "mag_x,mag_y,mag_z," +
                    "pressure," +
                    "latitude,longitude,altitude\n"
        )


        fileStatus =
            "Recording: $fileName"
    }


    private fun escapeCsv(
        value: String
    ): String {

        val safeValue =
            value.replace(
                "\"",
                "\"\""
            )


        return "\"$safeValue\""
    }


    private fun writeCsvLine(
        timestamp: String
    ) {

        sampleCount++


        var lat = ""
        var lon = ""
        var alt = ""


        if (
            sampleCount % 50 == 1
        ) {

            lat =
                gpsLat

            lon =
                gpsLon

            alt =
                gpsAlt
        }


        /*
         * If USB is disconnected, latestObdSpeed is cleared.
         *
         * Therefore OBD speed becomes an empty CSV value instead
         * of repeating the last stale speed.
         */
        val speedForCsv =
            latestObdSpeed


        val safeObdRaw =
            escapeCsv(
                latestObdRaw
            )


        csvWriter?.append(

            "$timestamp," +
                    "$speedForCsv," +
                    "$latestDirection," +
                    "$safeObdRaw," +
                    "$accX,$accY,$accZ," +
                    "$gyroX,$gyroY,$gyroZ," +
                    "$magX,$magY,$magZ," +
                    "$pressure," +
                    "$lat,$lon,$alt\n"
        )
    }


    // ============================================================
    // SENSOR CALLBACK
    // ============================================================

    override fun onSensorChanged(
        event: SensorEvent?
    ) {

        if (event == null) {
            return
        }


        when (
            event.sensor.type
        ) {

            Sensor.TYPE_ACCELEROMETER -> {

                accX =
                    "%.4f".format(
                        event.values[0]
                    )

                accY =
                    "%.4f".format(
                        event.values[1]
                    )

                accZ =
                    "%.4f".format(
                        event.values[2]
                    )
            }


            Sensor.TYPE_GYROSCOPE -> {

                gyroX =
                    "%.4f".format(
                        event.values[0]
                    )

                gyroY =
                    "%.4f".format(
                        event.values[1]
                    )

                gyroZ =
                    "%.4f".format(
                        event.values[2]
                    )
            }


            Sensor.TYPE_MAGNETIC_FIELD -> {

                magX =
                    "%.4f".format(
                        event.values[0]
                    )

                magY =
                    "%.4f".format(
                        event.values[1]
                    )

                magZ =
                    "%.4f".format(
                        event.values[2]
                    )
            }


            Sensor.TYPE_PRESSURE -> {

                pressure =
                    "%.4f".format(
                        event.values[0]
                    )
            }
        }
    }


    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {
    }


    // ============================================================
    // TIME
    // ============================================================

    private fun getCurrentTime(): String {

        return formatSyncedTime(
            getSyncedNowMs()
        )
    }


    private fun getSyncedNowMs(): Long {

        return System.currentTimeMillis() +
                ntpOffsetMs
    }


    private fun formatSyncedTime(
        timeMs: Long
    ): String {

        val formatter =
            SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss.SSS",
                Locale.getDefault()
            )


        return formatter.format(
            Date(
                timeMs
            )
        )
    }


    // ============================================================
    // DESTROY
    // ============================================================

    override fun onDestroy() {

        /*
         * Stop loops before closing USB.
         */
        isRecording =
            false

        obdRunning =
            false


        scheduledStartTimer?.cancel()

        scheduledStartTimer =
            null


        recordingExecutor?.shutdownNow()

        recordingExecutor =
            null


        clockTimer?.cancel()

        clockTimer =
            null


        sensorManager.unregisterListener(
            this
        )


        stopGpsUpdates()


        closeObdPort()


        clearObdData()


        csvWriter?.flush()

        csvWriter?.close()

        csvWriter =
            null


        try {

            unregisterReceiver(
                usbPermissionReceiver
            )

        } catch (_: Exception) {
        }


        try {

            unregisterReceiver(
                usbAttachDetachReceiver
            )

        } catch (_: Exception) {
        }


        super.onDestroy()
    }


    // ============================================================
    // UI
    // ============================================================

    @Composable
    fun DataCollectorScreen() {

        Scaffold(
            modifier =
                Modifier.fillMaxSize()
        ) { innerPadding ->


            Column(

                modifier =
                    Modifier
                        .padding(
                            innerPadding
                        )
                        .padding(
                            12.dp
                        )
                        .fillMaxSize()
                        .verticalScroll(
                            rememberScrollState()
                        )
            ) {


                Text(
                    "Timestamp: $timestampText"
                )


                Text(
                    "OBD Speed: $obdSpeed km/h"
                )

                Text("ACC   X: $accX   Y: $accY   Z: $accZ")
                Text("GYRO  X: $gyroX   Y: $gyroY   Z: $gyroZ")
                Text("MAG   X: $magX   Y: $magY   Z: $magZ")
                Text("Pressure: $pressure")
                Text("GPS: $latitude, $longitude, $altitude")


                Spacer(
                    modifier =
                        Modifier.height(
                            12.dp
                        )
                )


                OutlinedTextField(

                    value =
                        scheduleTimeInput,

                    onValueChange = {

                        scheduleTimeInput =
                            it
                    },

                    label = {

                        Text(
                            "Start time: HH:mm"
                        )
                    },

                    placeholder = {

                        Text(
                            "Example: 18:40"
                        )
                    },

                    singleLine =
                        true,

                    modifier =
                        Modifier.fillMaxWidth()
                )


                Spacer(
                    modifier =
                        Modifier.height(
                            8.dp
                        )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { syncNtpTime() },
                        enabled = !isRecording,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Text("RESYNC NTP")
                    }

                    Button(
                        onClick = { retryUsbConnection() },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Text("RETRY USB")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))


                Text(
                    ntpStatus
                )


                Text(
                    currentSyncedTimeText
                )


                Text(
                    scheduleStatus
                )


                Spacer(
                    modifier =
                        Modifier.height(
                            8.dp
                        )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { prepareScheduledRecording() },
                        enabled = isNtpSynced && !isRecording,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text(
                            text = if (isNtpSynced) "START" else "DISABLED",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    Button(
                        onClick = {
                            scheduledStartTimer?.cancel()
                            scheduledStartTimer = null

                            if (!isRecording) {
                                scheduleStatus = "Schedule: canceled"
                            }

                            stopRecording()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text(
                            text = "STOP",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }


                Spacer(
                    modifier =
                        Modifier.height(
                            20.dp
                        )
                )


                Button(
                    onClick = {
                        val newDirection = if (latestDirection == 1) -1 else 1
                        latestDirection = newDirection
                        directionUi = newDirection
                    },
                    enabled = isRecording,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (directionUi == 1) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                ) {
                    Text(
                        text = if (directionUi == 1) {
                            "전진 주행 중"
                        } else {
                            "후진 주행 중"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                }


                Spacer(
                    modifier =
                        Modifier.height(
                            8.dp
                        )
                )


                Text(

                    text =
                        fileStatus,

                    style =
                        MaterialTheme
                            .typography
                            .bodyMedium
                )


                Text(

                    text =
                        obdStatus,

                    style =
                        MaterialTheme
                            .typography
                            .bodyMedium
                )


                Text(
                    text = usbPermissionDebug,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

