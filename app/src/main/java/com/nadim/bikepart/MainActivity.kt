package com.nadim.bikepart

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.notifications.BikePartMessagingService
import com.nadim.bikepart.ui.ShopApp
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val memberReviewRequest = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        memberReviewRequest.value = intent.hasExtra(BikePartMessagingService.EXTRA_PENDING_UID)
        enableEdgeToEdge()
        setContent {
            val openReview by memberReviewRequest.collectAsStateWithLifecycle()
            ShopApp(openMemberReview = openReview, onMemberReviewHandled = { memberReviewRequest.value = false })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        memberReviewRequest.value = intent.hasExtra(BikePartMessagingService.EXTRA_PENDING_UID)
    }
}
