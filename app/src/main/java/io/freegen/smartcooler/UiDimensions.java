package io.freegen.smartcooler;

/**
 * Pixel-identical native UI measurements.
 *
 * *_DP values are density-independent pixels; convert using screen density
 * before passing them to a View. *_SP values are text sizes passed
 * directly to TextView.setTextSize(), preserving Android's font scaling.
 *
 * Keep unrelated measurements separate even when their current values match,
 * so each part of the interface can be adjusted without affecting the others.
 */
final class UiDimensions {
    private UiDimensions() { }

    // Device chooser window and header.
    static final int CHOOSER_SIDE_PADDING_DP = 12;
    static final int CHOOSER_TOP_PADDING_DP = 12;
    static final int CHOOSER_BOTTOM_PADDING_DP = 14;
    static final int HEADER_TITLE_HEIGHT_DP = 42;
    static final int HEADER_PROGRESS_WIDTH_DP = 48;
    static final int HEADER_ACTION_SIZE_DP = 44;
    static final int HEADER_RING_SIZE_DP = 22;
    static final int HEADER_DIVIDER_MARGIN_TOP_DP = 12;
    static final int SEPARATOR_HEIGHT_DP = 1;

    // Saved device list and footer.
    static final int LIST_TOP_PADDING_DP = 16;
    static final int LIST_BOTTOM_PADDING_DP = 6;
    static final int FOOTER_DIVIDER_MARGIN_TOP_DP = 16;
    static final int FOOTER_TOP_PADDING_DP = 12;
    static final int FOOTER_ACTION_PADDING_HORIZONTAL_DP = 4;
    static final int FOOTER_ACTION_PADDING_VERTICAL_DP = 8;

    static final int FOOTER_SPACER_HEIGHT_DP = 2;
    static final int EMPTY_HORIZONTAL_PADDING_DP = 12;
    static final int EMPTY_TOP_PADDING_DP = 45;
    static final int EMPTY_BOTTOM_PADDING_DP = 18;
    static final int EMPTY_HINT_MARGIN_TOP_DP = 12;

    // Device cards and settings buttons.
    static final int CARD_PADDING_HORIZONTAL_DP = 12;
    static final int CARD_PADDING_VERTICAL_DP = 15;
    static final int CARD_CORNER_RADIUS_DP = 12;
    static final int CARD_BORDER_WIDTH_DP = 0;
    static final int CARD_GAP_BOTTOM_DP = 11;
    static final int CARD_IP_MARGIN_TOP_DP = 5;
    static final int CARD_BADGE_MARGIN_START_DP = 12;
    static final int CARD_BADGE_PADDING_HORIZONTAL_DP = 10;
    static final int CARD_BADGE_PADDING_VERTICAL_DP = 3;
    static final int CARD_BADGE_CORNER_RADIUS_DP = 12;
    static final int SETTINGS_BUTTON_SIZE_DP = 44;
    static final int SETTINGS_BUTTON_ICON_PADDING_DP = 10;
    static final int SETTINGS_BUTTON_CORNER_RADIUS_DP = 8;
    static final int SETTINGS_BUTTON_BORDER_WIDTH_DP = 0;

    // Device editor and manual IP dialog.
    static final int DIALOG_CONTENT_HORIZONTAL_DP = 22;
    static final int DIALOG_CONTENT_TOP_DP = 18;
    static final int DIALOG_VERSION_LABEL_TOP_DP = 15;
    static final int DIALOG_VERSION_LABEL_BOTTOM_DP = 4;
    static final int DIALOG_RADIO_OPTION_END_DP = 12;
    static final int DIALOG_CHECKBOX_MIN_HEIGHT_DP = 48;
    static final int DIALOG_CHECKBOX_MARGIN_TOP_DP = 16;
    static final int MANUAL_IP_FIELD_SIDE_PADDING_DP = 22;
    static final int DIALOG_CLEAR_CACHE_MARGIN_TOP_DP = 8;
    static final int DIALOG_CLEAR_CACHE_MIN_HEIGHT_DP = 48;

    // Connection status and crash recovery.
    static final int STATUS_PANEL_HORIZONTAL_PADDING_DP = 28;
    static final int STATUS_PANEL_VERTICAL_PADDING_DP = 24;
    static final int STATUS_PROGRESS_SIZE_DP = 42;
    static final int STATUS_PROGRESS_MARGIN_BOTTOM_DP = 22;
    static final int STATUS_DETAIL_PADDING_TOP_DP = 12;
    static final int RECOVERY_CONTENT_PADDING_DP = 24;

    // Typography (sp).
    static final int TEXT_HEADER_SP = 18;
    static final int TEXT_BODY_SP = 14;
    static final int TEXT_STATUS_TITLE_SP = 19;
    static final int TEXT_CARD_NAME_SP = 16;
    static final int TEXT_IP_SP = 12;
    static final int TEXT_CARD_BADGE_SP = 12;
    static final int TEXT_RECOVERY_TITLE_SP = 22;
    static final int TEXT_RECOVERY_DETAIL_SP = 15;
    static final int TEXT_EMPTY_HINT_SP = 12;
}
