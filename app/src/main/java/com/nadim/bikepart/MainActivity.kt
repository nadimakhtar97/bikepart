package com.nadim.bikepart

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.notifications.FcmTokenRegistrar
import com.nadim.bikepart.notifications.ApprovalNotificationTap
import com.nadim.bikepart.notifications.ApprovalNotificationHint
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val memberReviewRequest = MutableStateFlow(false)
    private val approvalHint = MutableStateFlow<ApprovalNotificationHint?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        memberReviewRequest.value = intent.hasExtra(FcmTokenRegistrar.EXTRA_PENDING_UID)
        approvalHint.value = if (savedInstanceState == null) ApprovalNotificationTap.parse(intent)
        else savedInstanceState.getBundle("approvalHint")?.let { bundle ->
            ApprovalNotificationHint.parse(bundle.keySet().associateWith { bundle.getString(it).orEmpty() })
        }
        enableEdgeToEdge()
        setContent {
            val openReview by memberReviewRequest.collectAsStateWithLifecycle()
            val hint by approvalHint.collectAsStateWithLifecycle()
            ShopApp(openMemberReview = openReview, onMemberReviewHandled = { memberReviewRequest.value = false },
                openApprovalHint = hint?.data(), onApprovalHintHandled = { handled ->
                    if (approvalHint.value?.data() == handled) {
                        approvalHint.value = null
                        if (ApprovalNotificationTap.parse(intent)?.data() == handled) {
                            setIntent(Intent(intent).apply { handled.keys.forEach { removeExtra(it) } })
                        }
                    }
                })
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        approvalHint.value?.let { hint ->
            outState.putBundle("approvalHint", Bundle().apply { hint.data().forEach { (key, value) -> putString(key, value) } })
        }
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val hint = ApprovalNotificationTap.parse(intent)
        // A push hint has its own pending state, not a new base activity identity.
        // Keep the original launch intent so navigation/recreation cannot replay it.
        if (hint == null) setIntent(intent)
        memberReviewRequest.value = intent.hasExtra(FcmTokenRegistrar.EXTRA_PENDING_UID)
        approvalHint.value = hint
    }
}
