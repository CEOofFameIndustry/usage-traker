package com.fameindustry.usagetracker.net

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Support the author": one-time tips through Google Play Billing (Play doesn't allow outside payment
 * links for tips to the developer). The products are consumable, so the same tip can be given again;
 * nothing in the app is unlocked by them, so there's no entitlement to verify on a server.
 * Create in Play Console → Monetize → In-app products: tip_small, tip_medium, tip_large.
 */
object Tips {
    val PRODUCTS = listOf("tip_small", "tip_medium", "tip_large")

    sealed interface State {
        data object Loading : State
        /** Not installed from Play, no Play Store, or the products aren't set up yet. */
        data object Unavailable : State
        data class Ready(val products: List<ProductDetails>) : State
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    /** Fires once per completed tip. */
    private val _thanks = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val thanks: SharedFlow<Unit> = _thanks

    private var client: BillingClient? = null

    fun connect(ctx: Context) {
        val c = client ?: BillingClient.newBuilder(ctx.applicationContext)
            .setListener { result, purchases ->
                if (result.responseCode == BillingResponseCode.OK) purchases?.forEach(::consume)
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
            .also { client = it }
        if (c.isReady) return query(c)
        _state.value = State.Loading
        c.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode != BillingResponseCode.OK) {
                    _state.value = State.Unavailable
                    return
                }
                query(c)
                // A tip paid later (pending payment) or not consumed because the app closed: finish it now.
                c.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(ProductType.INAPP).build()) { r, list ->
                    if (r.responseCode == BillingResponseCode.OK) list.forEach(::consume)
                }
            }

            override fun onBillingServiceDisconnected() {
                client = null
            }
        })
    }

    private fun query(c: BillingClient) {
        val params = QueryProductDetailsParams.newBuilder().setProductList(
            PRODUCTS.map { QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(ProductType.INAPP).build() },
        ).build()
        c.queryProductDetailsAsync(params) { result, details ->
            val list = details.productDetailsList.sortedBy { PRODUCTS.indexOf(it.productId) }
            _state.value = if (result.responseCode == BillingResponseCode.OK && list.isNotEmpty()) State.Ready(list) else State.Unavailable
        }
    }

    fun price(p: ProductDetails): String = p.oneTimePurchaseOfferDetailsList?.firstOrNull()?.formattedPrice ?: ""

    fun buy(activity: Activity, p: ProductDetails) {
        val c = client ?: return
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(p)
        p.oneTimePurchaseOfferDetailsList?.firstOrNull()?.offerToken?.let { item.setOfferToken(it) }
        c.launchBillingFlow(activity, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build())
    }

    private fun consume(p: Purchase) {
        if (p.purchaseState != Purchase.PurchaseState.PURCHASED) return // pending: finished on a later connect
        val c = client ?: return
        c.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(p.purchaseToken).build()) { r, _ ->
            if (r.responseCode == BillingResponseCode.OK) _thanks.tryEmit(Unit)
        }
    }
}
