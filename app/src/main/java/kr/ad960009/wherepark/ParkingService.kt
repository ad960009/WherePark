package kr.ad960009.wherepark

import android.annotation.SuppressLint
import android.app.*
import android.appwidget.AppWidgetManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.google.android.gms.location.*

/**
 * 차량 블루투스 연결이 끊겼을 때만 실행되어 주차 위치를 탐색합니다.
 * (연결될 때는 ParkingReceiver가 이 서비스를 멈춥니다.)
 *
 * 배터리를 아끼기 위해:
 * - 등록된 비콘 주소로만 필터링해 스캔합니다. 비콘 옆을 지나가기만 해도 잡히도록 LOW_LATENCY는 유지합니다.
 * - 등록 비콘을 찾으면 GPS를 바로 끄고, 강한 신호면 몇 초 뒤 탐색을 끝냅니다.
 * - 충분히 정확한 GPS 위치를 얻으면 GPS는 끕니다. 다만 주차 후 비콘까지 걸어가는 데 몇 분 걸릴 수 있어,
 *   비콘을 등록해 두었다면 GPS 위치만으로는 탐색을 끝내지 않고 최대 5분까지 비콘을 기다립니다.
 */
class ParkingService : Service() {

    private var bluetoothAdapter: BluetoothAdapter? = null
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    private var isScanning = false
    private var isBleScanning = false
    private var isLocationUpdating = false
    private var finished = false

    // 탐색 종료 예정 시각(SystemClock.uptimeMillis 기준). 조기 종료 시 앞당겨집니다.
    private var finishAt = Long.MAX_VALUE

    // 등록된 비콘 주소 → 별명. 스캔 콜백마다 SharedPreferences를 읽지 않도록 시작할 때 한 번만 만듭니다.
    private var beaconAliases: Map<String, String> = emptyMap()
    private var scanFilters: List<ScanFilter> = emptyList()

    private var bestRssi = -100
    private var bestLocation: String? = null
    private var beaconFound = false

    private var bestAccuracy = Float.MAX_VALUE
    private var bestLatitude = 0.0
    private var bestLongitude = 0.0

    private val finishRunnable = Runnable { finishParkingScan() }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (location in result.locations) {
                if (location.accuracy <= Constants.MAX_LOCATION_ACCURACY_METERS &&
                    location.accuracy < bestAccuracy) {

                    bestAccuracy = location.accuracy
                    bestLatitude = location.latitude
                    bestLongitude = location.longitude
                }
            }

            if (bestAccuracy <= Constants.GOOD_LOCATION_ACCURACY_METERS) {
                // 충분히 정확한 위치를 얻었으니 GPS는 더 켤 필요가 없습니다.
                stopLocationUpdates()
                // 찾을 비콘이 없으면 바로 끝냅니다. 비콘이 있으면 걸어가서 잡힐 때까지 기다립니다.
                if (beaconAliases.isEmpty()) requestFinish(0)
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val alias = beaconAliases[result.device.address] ?: return
            val rssi = result.rssi
            if (rssi <= Constants.MIN_RSSI_THRESHOLD) return

            if (!beaconFound) {
                beaconFound = true
                // 등록 비콘이 보이면 실내 주차장이므로 GPS는 필요 없습니다.
                stopLocationUpdates()
            }

            saveParkingLocation(alias, rssi)

            if (rssi >= Constants.STRONG_RSSI_THRESHOLD) {
                requestFinish(Constants.BEACON_SETTLE_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "WherePark:ParkingScanWakeLock"
        )

        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService로 시작되었으므로 어떤 경우든 먼저 startForeground를 호출해야
        // "startForeground를 호출하지 않음" 예외가 나지 않습니다.
        val notification = createNotification("어디파킹", "차량 연결 해제: 주차 위치 탐색 중...")
        startForeground(Constants.NOTIFICATION_ID, notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)

        if (intent?.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
            startParkingScan()
        } else if (!isScanning) {
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startParkingScan() {
        if (isScanning) return
        isScanning = true
        finished = false
        bestRssi = -100
        bestLocation = null
        beaconFound = false
        bestAccuracy = Float.MAX_VALUE
        finishAt = Long.MAX_VALUE

        // 화면이 꺼져 있어도 종료 타이머가 제때 돌도록 탐색 동안만 WakeLock을 잡습니다.
        // 탐색이 일찍 끝나면 finishParkingScan에서 바로 해제합니다.
        wakeLock?.acquire(Constants.PARKING_SCAN_DURATION_MS + 10_000L)

        updateNotification("차량 연결 해제: 주차 위치 탐색 중...", finalPersistent = true)
        updateWidgetWithStatus(Constants.MSG_SCANNING)

        loadBeacons()
        if (scanFilters.isNotEmpty()) {
            startBleScan(ScanSettings.SCAN_MODE_LOW_LATENCY)
        }

        startLocationUpdates()

        requestFinish(Constants.PARKING_SCAN_DURATION_MS)
    }

    private fun loadBeacons() {
        val prefs = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
        // 비콘은 "주소 → 별명" 형태로 저장되어 있습니다. 다른 설정 키와 구분하려고 주소 형식만 고릅니다.
        beaconAliases = prefs.all
            .filter { (key, value) -> value is String && BluetoothAdapter.checkBluetoothAddress(key) }
            .mapValues { it.value as String }
        scanFilters = beaconAliases.keys.map { ScanFilter.Builder().setDeviceAddress(it).build() }
    }

    /** 탐색 종료를 delayMs 뒤로 예약합니다. 이미 더 이른 종료가 예약되어 있으면 그대로 둡니다. */
    private fun requestFinish(delayMs: Long) {
        if (finished) return
        val target = SystemClock.uptimeMillis() + delayMs
        if (target >= finishAt) return
        finishAt = target
        handler.removeCallbacks(finishRunnable)
        handler.postAtTime(finishRunnable, target)
    }

    private fun finishParkingScan() {
        if (finished) return
        finished = true
        cancelPendingWork()
        stopBleScan()
        stopLocationUpdates()
        isScanning = false

        val prefs = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
        var finalLoc = prefs.getString(Constants.KEY_LAST_PARKING_LOCATION, Constants.MSG_NOT_FOUND)

        if (finalLoc == Constants.MSG_SCANNING) {
            if (bestAccuracy != Float.MAX_VALUE) {
                finalLoc = Constants.MSG_OUTDOOR
                prefs.edit {
                    putString(Constants.KEY_LAST_PARKING_LOCATION, Constants.MSG_OUTDOOR)
                    putFloat(Constants.KEY_LAST_LATITUDE, bestLatitude.toFloat())
                    putFloat(Constants.KEY_LAST_LONGITUDE, bestLongitude.toFloat())
                    putFloat(Constants.KEY_LAST_ACCURACY, bestAccuracy)
                    putLong(Constants.KEY_LAST_PARKING_TIME, System.currentTimeMillis())
                }
            } else {
                finalLoc = Constants.MSG_NOT_FOUND
                prefs.edit { putString(Constants.KEY_LAST_PARKING_LOCATION, Constants.MSG_NOT_FOUND) }
            }
        }

        updateNotification("주차 기록 완료: $finalLoc", finalPersistent = false)
        updateWidgetWithStatus(finalLoc ?: Constants.MSG_NOT_FOUND)

        releaseWakeLock()
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan(scanMode: Int) {
        val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .build()
        scanner.startScan(scanFilters, settings, scanCallback)
        isBleScanning = true
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        if (isBleScanning) {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
            isBleScanning = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000)
            .setMinUpdateIntervalMillis(2000)
            .build()

        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, Looper.getMainLooper())
        isLocationUpdating = true
    }

    private fun stopLocationUpdates() {
        if (isLocationUpdating) {
            fusedLocationClient.removeLocationUpdates(locationCallback)
            isLocationUpdating = false
        }
    }

    private fun cancelPendingWork() {
        handler.removeCallbacks(finishRunnable)
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    private fun saveParkingLocation(alias: String, rssi: Int) {
        if (rssi > bestRssi) {
            bestRssi = rssi
            bestLocation = alias

            getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE).edit {
                putString(Constants.KEY_LAST_PARKING_LOCATION, alias)
                putLong(Constants.KEY_LAST_PARKING_TIME, System.currentTimeMillis())
            }
            updateNotification("주차 위치 탐색 중... 현재 최적: $alias", finalPersistent = true)
            updateWidget()
        }
    }

    private fun createNotification(title: String, content: String): Notification {
        return NotificationCompat.Builder(this, Constants.CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(content: String, finalPersistent: Boolean) {
        val notification = NotificationCompat.Builder(this, Constants.CHANNEL_ID)
            .setContentTitle("어디파킹")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(finalPersistent)
            .build()

        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(Constants.NOTIFICATION_ID, notification)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            Constants.CHANNEL_ID,
            Constants.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun updateWidget() {
        val intent = Intent(this, ParkingWidgetProvider::class.java)
        intent.action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
        val ids = AppWidgetManager.getInstance(application).getAppWidgetIds(
            ComponentName(application, ParkingWidgetProvider::class.java)
        )
        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
        sendBroadcast(intent)
    }

    private fun updateWidgetWithStatus(status: String) {
        val prefs = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
        prefs.edit { putString(Constants.KEY_LAST_PARKING_LOCATION, status) }
        updateWidget()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 시스템이 서비스를 중간에 종료하거나(차 재연결 등) stopService로 멈춘 경우에도
        // BLE 스캔·GPS 요청·WakeLock이 남지 않도록 모두 해제합니다.
        cancelPendingWork()
        stopBleScan()
        stopLocationUpdates()
        releaseWakeLock()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
