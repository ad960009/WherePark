package kr.ad960009.wherepark

import android.appwidget.AppWidgetManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.edit

class ParkingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val myCarAddress = prefs.getString(Constants.KEY_MY_CAR_ADDRESS, null)

        // 내 차 주소와 일치하는지 확인
        if (myCarAddress == null || device?.address != myCarAddress) return

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                // 주행 중에는 서비스를 띄우지 않습니다(포그라운드 서비스가 오래 떠 있으면 배터리 경고의 원인).
                // 주차 탐색이 진행 중이었다면(연결이 잠깐 끊겼다 다시 붙은 경우 포함) 취소합니다.
                context.stopService(Intent(context, ParkingService::class.java))

                prefs.edit { putString(Constants.KEY_LAST_PARKING_LOCATION, Constants.MSG_DRIVING) }
                updateWidget(context)
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                // 연결 해제 시에만 서비스를 실행해 주차 위치를 탐색합니다.
                val serviceIntent = Intent(context, ParkingService::class.java).apply {
                    this.action = action
                    putExtra(BluetoothDevice.EXTRA_DEVICE, device)
                }
                ContextCompat.startForegroundService(context, serviceIntent)
            }
        }
    }

    private fun updateWidget(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, ParkingWidgetProvider::class.java))
        val intent = Intent(context, ParkingWidgetProvider::class.java).apply {
            this.action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
        }
        context.sendBroadcast(intent)
    }
}
