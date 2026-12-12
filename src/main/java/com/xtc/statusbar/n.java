package com.xtc.statusbar;

/**
 * Status tip sink contract of the vendor status bar.
 *
 * Vendor reference: {@code com.xtc.statusbar.n} (compiled from
 * XTCStatusBarTipView) - other system modules call {@link #a(String)} for an
 * informational tip and {@link #b(String)} for an error (red) tip; both are
 * rendered by the {@link StatusTipView} overlay at {@code @+id/stv_tip}.
 *
 * Kept as a package-level interface with the original method names so the
 * rebuilt status bar stays source-compatible with vendor callers.
 */
interface n {

    /** Informational tip (white text). */
    void a(String str);

    /** Error tip (vendor red text). */
    void b(String str);
}
