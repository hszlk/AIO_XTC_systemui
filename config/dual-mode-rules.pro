# Keep all existing app members; shrink only the newly added animation libraries.
-keep,allowobfuscation class !com.airbnb.lottie.**,!okio.**,!androidx.collection.**,!androidx.core.os.TraceCompat,!androidx.core.util.**,!androidx.core.view.animation.**,** { *; }

# Only unused TextDelegate members mention this view. The build asserts that
# the reference is gone after shrinking the drawable and its dependencies.
-dontwarn com.airbnb.lottie.LottieAnimationView
