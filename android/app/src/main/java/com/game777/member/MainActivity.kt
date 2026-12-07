package com.game777.member

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.fragment.app.FragmentActivity
import com.game777.member.ui.GameTheme

// BiometricPrompt 需要 FragmentActivity。
// AppNav() 依產品變體不同：src/member（會員 APP）／src/admin（管理 APP）
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 防點擊劫持：有其他 APP 的視窗覆蓋在上面時不接受點擊
        window.decorView.filterTouchesWhenObscured = true
        setContent { GameTheme { AppNav() } }
    }
}
