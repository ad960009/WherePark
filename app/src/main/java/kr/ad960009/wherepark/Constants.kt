package kr.ad960009.wherepark

object Constants {
    const val PREFS_NAME = "WhereParkPrefs"

    const val KEY_MY_CAR_NAME = "MY_CAR_NAME"
    const val KEY_MY_CAR_ADDRESS = "MY_CAR_ADDRESS"
    const val KEY_LAST_PARKING_LOCATION = "LAST_PARKING_LOCATION"
    const val KEY_LAST_PARKING_TIME = "LAST_PARKING_TIME"
    const val KEY_LAST_LATITUDE = "LAST_LATITUDE"
    const val KEY_LAST_LONGITUDE = "LAST_LONGITUDE"
    const val KEY_LAST_ACCURACY = "LAST_ACCURACY"

    const val CHANNEL_ID = "PARKING_CHANNEL"
    const val CHANNEL_NAME = "주차 서비스 기록"
    const val NOTIFICATION_ID = 1

    const val SCAN_DURATION_MS = 10000L
    // 주차 탐색 최대 시간. 아래 조기 종료 조건을 만족하면 그보다 일찍 끝납니다.
    const val PARKING_SCAN_DURATION_MS = 300000L
    const val MIN_RSSI_THRESHOLD = -85
    const val MAX_LOCATION_ACCURACY_METERS = 500f

    // 이 세기 이상으로 등록 비콘이 잡히면, 잠깐(BEACON_SETTLE_MS) 더 보고 가장 센 비콘으로 확정합니다.
    const val STRONG_RSSI_THRESHOLD = -70
    const val BEACON_SETTLE_MS = 5000L

    // GPS 오차가 이 값 이하이면 충분히 정확하다고 보고 GPS를 끕니다(비콘이 없으면 탐색도 끝냅니다).
    const val GOOD_LOCATION_ACCURACY_METERS = 20f

    const val MSG_SCANNING = "탐색 중 🎯"
    const val MSG_NOT_FOUND = "알 수 없음"
    const val MSG_DRIVING = "주행 중 🚗"
    const val MSG_OUTDOOR = "야외"
}
