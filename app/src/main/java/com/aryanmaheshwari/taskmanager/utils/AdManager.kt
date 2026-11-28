package com.aryanmaheshwari.taskmanager.utils

import android.app.Activity
import android.content.Context
import android.util.Log
import com.aryanmaheshwari.taskmanager.BuildConfig
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import android.widget.Toast

/**
 * AdManager handles loading and showing of Interstitial and Rewarded Ads.
 * It automatically switches between Test and Production IDs based on BuildConfig.DEBUG.
 */
object AdManager {
    private const val TAG = "AdManager"

    // TEST IDs (Standard Google AdMob Test IDs)
    private const val BANNER_TEST_ID = "ca-app-pub-3940256099942544/6300978111"
    private const val INTERSTITIAL_TEST_ID = "ca-app-pub-3940256099942544/1033173712"
    private const val REWARDED_TEST_ID = "ca-app-pub-3940256099942544/5224354917"

    // PRODUCTION IDs
    private const val BANNER_PROD_ID = "ca-app-pub-7573894623963915/8806277771"
    private const val INTERSTITIAL_PROD_ID = "ca-app-pub-7573894623963915/8364993255"
    private const val REWARDED_PROD_ID = "ca-app-pub-7573894623963915/2530114589"

    private var mInterstitialAd: InterstitialAd? = null
    private var mRewardedAd: RewardedAd? = null
    @Volatile
    private var isLoadingInterstitial = false
    @Volatile
    private var isLoadingRewarded = false

    fun getBannerId(): String = if (BuildConfig.DEBUG) BANNER_TEST_ID else BANNER_PROD_ID
    private fun getInterstitialId(): String = if (BuildConfig.DEBUG) INTERSTITIAL_TEST_ID else INTERSTITIAL_PROD_ID
    private fun getRewardedId(): String = if (BuildConfig.DEBUG) REWARDED_TEST_ID else REWARDED_PROD_ID

    fun loadInterstitialAd(context: Context) {
        if (mInterstitialAd != null || isLoadingInterstitial) return
        isLoadingInterstitial = true
        val appContext = context.applicationContext
        val adRequest = AdRequest.Builder().build()
        InterstitialAd.load(appContext, getInterstitialId(), adRequest, object : InterstitialAdLoadCallback() {
            override fun onAdFailedToLoad(adError: LoadAdError) {
                Log.e(TAG, "Interstitial fail: ${adError.message}")
                isLoadingInterstitial = false
                mInterstitialAd = null
            }

            override fun onAdLoaded(interstitialAd: InterstitialAd) {
                Log.d(TAG, "Interstitial loaded")
                isLoadingInterstitial = false
                mInterstitialAd = interstitialAd
            }
        })
    }

    fun showInterstitialAd(activity: Activity, onAdDismissed: () -> Unit) {
        val appContext = activity.applicationContext
        val ad = mInterstitialAd
        if (ad != null) {
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    Log.d(TAG, "Interstitial dismissed")
                    mInterstitialAd = null
                    loadInterstitialAd(appContext)
                    onAdDismissed()
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Interstitial show fail: ${adError.message}")
                    mInterstitialAd = null
                    loadInterstitialAd(appContext)
                    onAdDismissed()
                }
            }
            ad.show(activity)
        } else {
            Log.d(TAG, "Interstitial not ready")
            loadInterstitialAd(appContext)
            onAdDismissed()
        }
    }

    fun loadRewardedAd(context: Context) {
        if (mRewardedAd != null || isLoadingRewarded) return
        isLoadingRewarded = true
        val appContext = context.applicationContext
        val adRequest = AdRequest.Builder().build()
        RewardedAd.load(appContext, getRewardedId(), adRequest, object : RewardedAdLoadCallback() {
            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                Log.e(TAG, "Rewarded ad fail: ${loadAdError.message}")
                isLoadingRewarded = false
                mRewardedAd = null
            }

            override fun onAdLoaded(rewardedAd: RewardedAd) {
                Log.d(TAG, "Rewarded ad loaded")
                isLoadingRewarded = false
                mRewardedAd = rewardedAd
            }
        })
    }

    fun showRewardedAd(activity: Activity, onUserEarnedReward: () -> Unit, onAdDismissed: () -> Unit) {
        val appContext = activity.applicationContext
        val ad = mRewardedAd
        if (ad != null) {
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    Log.d(TAG, "Rewarded dismissed")
                    mRewardedAd = null
                    loadRewardedAd(appContext)
                    onAdDismissed()
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Rewarded show fail: ${adError.message}")
                    mRewardedAd = null
                    loadRewardedAd(appContext)
                    onAdDismissed()
                }
            }
            ad.show(activity) { rewardItem ->
                Log.d(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
                onUserEarnedReward()
            }
        } else {
            Log.d(TAG, "Rewarded not ready")
            Toast.makeText(activity, "Ad is not ready yet. Please try again in a few seconds.", Toast.LENGTH_SHORT).show()
            loadRewardedAd(appContext)
            onAdDismissed()
        }
    }
}
