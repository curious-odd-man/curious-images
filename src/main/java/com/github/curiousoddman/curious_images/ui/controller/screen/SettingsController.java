package com.github.curiousoddman.curious_images.ui.controller.screen;

import org.kordamp.ikonli.javafx.FontIcon;
import com.github.curiousoddman.curious_images.config.AiConfig;
import com.github.curiousoddman.curious_images.config.AiExecutionProvider;
import com.github.curiousoddman.curious_images.config.AiSettingsService;
import com.github.curiousoddman.curious_images.config.RuntimeSettingsBootstrap;
import com.github.curiousoddman.curious_images.domain.shortcuts.ShortcutRegistry;
import com.github.curiousoddman.curious_images.model.ShortcutAction;
import com.github.curiousoddman.curious_images.ui.nodes.DurationSpinner;
import com.github.curiousoddman.curious_images.ui.styles.CssClasses;
import com.github.curiousoddman.curious_images.ui.util.AlertHelper;
import com.github.curiousoddman.curious_images.ui.util.UiUtils;
import javafx.animation.PauseTransition;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.net.URL;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.function.IntConsumer;

/**
 * Controller for {@code settings.fxml}.
 * <p>
 * Two groups of controls, visually separated:
 * <ul>
 *     <li><b>Live</b> settings (performance + album tuning) apply immediately via
 *     {@link AiSettingsService} as soon as the user changes them - no "Save" button needed for
 *     these, though closing via "Done" is the expected flow.</li>
 *     <li><b>Restart required</b> settings (storage paths) are staged in memory and only written
 *     to {@link RuntimeSettingsBootstrap}'s file when the user clicks "Save &amp; close", with a
 *     clear note that they take effect on next launch.</li>
 * </ul>
 */
@Lazy
@Slf4j
@Component
@RequiredArgsConstructor
public class SettingsController implements Initializable {

    private final AiSettingsService aiSettingsService;
    private final ShortcutRegistry  shortcutRegistry;

    @Value("${app.ai.index-root}")
    private String currentIndexRoot;
    @Value("${app.thumbnail-cache.dir}")
    private String currentThumbnailCacheDir;

    // ── Performance (live) ──────────────────────────────────────────────────────
    @FXML
    public ChoiceBox<AiExecutionProvider> executionProviderChoice;
    @FXML
    public Spinner<Integer>               intraOpThreadsSpinner;
    @FXML
    public Spinner<Integer>               dedupeThreadCountSpinner;
    @FXML
    public CheckBox                       faceOnlyCheckBox;

    // ── Album tuning (live) ──────────────────────────────────────────────────────
    @FXML
    public DurationSpinner  eventGapSpinner;
    @FXML
    public Spinner<Integer> minEventSizeSpinner;
    @FXML
    public Spinner<Integer> minLocationSizeSpinner;
    @FXML
    public Spinner<Integer> minClusterSizeSpinner;
    @FXML
    public Spinner<Double>  minClusterSimilaritySpinner;

    // ── Video frame sampling (live) ───────────────────────────────────────────
    @FXML
    public Spinner<Integer> videoFrameSampleCountSpinner;
    @FXML
    public DurationSpinner  videoFrameSampleIntervalSpinner;

    // ── Storage (restart required) ───────────────────────────────────────────────
    @FXML
    public TextField modelDirField;
    @FXML
    public TextField indexRootField;
    @FXML
    public TextField thumbnailCacheDirField;
    @FXML
    public Label     restartNoticeLabel;

    @FXML
    public VBox root;

    // ── Keyboard shortcuts ────────────────────────────────────────────────────────
    @FXML
    public VBox  shortcutsListBox;
    @FXML
    public Label shortcutConflictWarningLabel;

    private boolean initializing = true;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        AiConfig config = aiSettingsService.config();

        // Performance
        executionProviderChoice.getItems()
                               .setAll(AiExecutionProvider.values());
        executionProviderChoice.setValue(config.getAiExecutionProvider());
        executionProviderChoice.setOnAction(e -> {
            if (!initializing) {
                aiSettingsService.setExecutionProvider(executionProviderChoice.getValue());
            }
        });

        intraOpThreadsSpinner.setValueFactory(intFactory(1, 64, config.getOnnxIntraOpThreads()));
        onIntChange(intraOpThreadsSpinner, aiSettingsService::setIntraOpThreads);

        dedupeThreadCountSpinner.setValueFactory(intFactory(1, 32, config.getDuplicateDetectionThreadCount()));
        onIntChange(dedupeThreadCountSpinner, aiSettingsService::setDuplicateDetectionThreadCount);

        faceOnlyCheckBox.setSelected(config.isAiPipelineFaceOnly());
        faceOnlyCheckBox.selectedProperty()
                        .addListener((obs, was, isNow) -> {
                            if (!initializing) {
                                aiSettingsService.setFaceOnly(isNow);
                            }
                        });

        // Album tuning
        eventGapSpinner.setDuration(config.getAlbumEventsGap());
        eventGapSpinner.durationProperty()
                       .addListener((obs, was, isNow) -> {
                           if (!initializing && isNow != null) {
                               aiSettingsService.setEventGapHours(isNow);
                           }
                       });

        minEventSizeSpinner.setValueFactory(intFactory(1, 200, config.getAlbumEventsMinPhotos()));
        onIntChange(minEventSizeSpinner, aiSettingsService::setAlbumEventMinPhotos);

        minLocationSizeSpinner.setValueFactory(intFactory(1, 200, config.getAlbumLocationsMinCellSize()));
        onIntChange(minLocationSizeSpinner, aiSettingsService::setAlbumLocationsMinCellSize);

        minClusterSizeSpinner.setValueFactory(intFactory(1, 500, config.getAlbumSimilaritiesMinClusterSize()));
        onIntChange(minClusterSizeSpinner, aiSettingsService::setAlbumSimilaritiesMinClusterSize);

        minClusterSimilaritySpinner.setValueFactory(
                new SpinnerValueFactory.DoubleSpinnerValueFactory(0.0, 1.0, config.getAlbumSimilaritiesMinSimilarity(), 0.05));
        minClusterSimilaritySpinner.valueProperty()
                                   .addListener((obs, was, isNow) -> {
                                       if (!initializing) {
                                           aiSettingsService.setAlbumSimilaritiesMinSimilarity(isNow.floatValue());
                                       }
                                   });

        // Video frame sampling
        videoFrameSampleCountSpinner.setValueFactory(intFactory(1, 20, config.getVideoFrameSampleCount()));
        onIntChange(videoFrameSampleCountSpinner, aiSettingsService::setVideoFrameSampleCount);

        videoFrameSampleIntervalSpinner.setDuration(config.getVideoFrameSampleInterval());
        videoFrameSampleIntervalSpinner.durationProperty()
                                       .addListener((obs, was, isNow) -> {
                                           if (!initializing && isNow != null) {
                                               aiSettingsService.setVideoFrameSampleInterval(isNow);
                                           }
                                       });

        // Storage (restart required)
        modelDirField.setText(config.getModelDir()
                                    .toString());
        indexRootField.setText(currentIndexRoot);
        thumbnailCacheDirField.setText(currentThumbnailCacheDir);

        initializing = false;

        buildShortcutsTab();
    }

    @FXML
    public void onSaveStorageSettings() {
        RuntimeSettingsBootstrap.save(Map.of(
                RuntimeSettingsBootstrap.KEY_MODEL_DIR, modelDirField.getText(),
                RuntimeSettingsBootstrap.KEY_INDEX_ROOT, indexRootField.getText(),
                RuntimeSettingsBootstrap.KEY_THUMBNAIL_CACHE_DIR, thumbnailCacheDirField.getText()
        ));
        AlertHelper.showInfo(root, "Saved",
                "Storage paths saved. Restart curiousImages for the new locations to take effect.");
    }

    @FXML
    public void onClose() {
        UiUtils.closeWindowOf(root);
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private SpinnerValueFactory<Integer> intFactory(int min, int max, int initial) {
        return new SpinnerValueFactory.IntegerSpinnerValueFactory(min, max, initial);
    }

    private void onIntChange(Spinner<Integer> spinner, IntConsumer apply) {
        spinner.valueProperty()
               .addListener((obs, was, isNow) -> {
                   if (!initializing && isNow != null) {
                       apply.accept(isNow);
                   }
               });
    }

    // ── Keyboard shortcuts ─────────────────────────────────────────────────────

    private final Map<ShortcutAction, HBox>   shortcutRows    = new EnumMap<>(ShortcutAction.class);
    private final Map<ShortcutAction, Button> shortcutButtons = new EnumMap<>(ShortcutAction.class);

    private void buildShortcutsTab() {
        shortcutsListBox.getChildren()
                        .clear();
        shortcutRows.clear();
        shortcutButtons.clear();
        for (ShortcutAction action : ShortcutAction.values()) {
            shortcutsListBox.getChildren()
                            .add(buildShortcutRow(action));
        }
    }

    private HBox buildShortcutRow(ShortcutAction action) {
        Label nameLabel = new Label(action.displayLabel());
        nameLabel.setMinWidth(280);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button captureButton = new Button();
        captureButton.setMinWidth(170);
        setButtonTextFromBinding(captureButton, action);
        captureButton.setOnAction(e -> beginCapture(captureButton, action));

        Button resetButton = new Button("Reset", new FontIcon("bi-arrow-counterclockwise"));
        resetButton.setOnAction(e -> {
            shortcutRegistry.resetToDefault(action);
            setButtonTextFromBinding(captureButton, action);
        });

        HBox row = new HBox(10, nameLabel, spacer, captureButton, resetButton);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        shortcutRows.put(action, row);
        shortcutButtons.put(action, captureButton);
        return row;
    }

    private void setButtonTextFromBinding(Button button, ShortcutAction action) {
        KeyCombination combo = shortcutRegistry.resolve(action);
        button.setText(combo.equals(KeyCombination.NO_MATCH) ? "Unbound" : combo.getDisplayText());
    }

    /**
     * Puts {@code button} into "recording" state: the next non-modifier key press becomes the
     * action's new binding (conflict handling — warn + newest-wins — happens in
     * {@link ShortcutRegistry#updateBinding}). Clicking away without pressing a key cancels
     * cleanly via the focus-lost listener rather than leaving the button stuck saying
     * "Press a key...".
     */
    private void beginCapture(Button button, ShortcutAction action) {
        button.setText("Press a key...");
        button.getStyleClass()
              .add(CssClasses.SHORTCUT_RECORDING);
        button.requestFocus();

        javafx.event.EventHandler<KeyEvent> keyHandler = new javafx.event.EventHandler<>() {
            @Override
            public void handle(KeyEvent e) {
                if (e.getCode()
                     .isModifierKey()) {
                    return; // wait for a real key, not just the modifier being held
                }
                button.removeEventHandler(KeyEvent.KEY_PRESSED, this);
                button.getStyleClass()
                      .remove(CssClasses.SHORTCUT_RECORDING);

                KeyCombination                newCombination = fromEvent(e);
                ShortcutRegistry.UpdateResult result         = shortcutRegistry.updateBinding(action, newCombination);
                setButtonTextFromBinding(button, action);
                result.bumpedAction()
                      .ifPresent(bumped -> {
                          setButtonTextFromBinding(shortcutButtons.get(bumped), bumped);
                          showConflictWarning(action, bumped);
                      });
                e.consume();
            }
        };
        button.addEventHandler(KeyEvent.KEY_PRESSED, keyHandler);

        button.focusedProperty()
              .addListener((obs, wasFocused, isFocused) -> {
                  if (!isFocused && button.getStyleClass()
                                          .contains(CssClasses.SHORTCUT_RECORDING)) {
                      button.removeEventHandler(KeyEvent.KEY_PRESSED, keyHandler);
                      button.getStyleClass()
                            .remove(CssClasses.SHORTCUT_RECORDING);
                      setButtonTextFromBinding(button, action);
                  }
              });
    }

    private KeyCombination fromEvent(KeyEvent e) {
        List<KeyCombination.Modifier> modifiers = new ArrayList<>();
        if (e.isControlDown()) {
            modifiers.add(KeyCombination.CONTROL_DOWN);
        }
        if (e.isShiftDown()) {
            modifiers.add(KeyCombination.SHIFT_DOWN);
        }
        if (e.isAltDown()) {
            modifiers.add(KeyCombination.ALT_DOWN);
        }
        if (e.isMetaDown()) {
            modifiers.add(KeyCombination.META_DOWN);
        }
        return new KeyCodeCombination(e.getCode(), modifiers.toArray(new KeyCombination.Modifier[0]));
    }

    /**
     * Warns (per the plan: "highlight on UI, newest assignment wins") that a rebind bumped another action.
     */
    private void showConflictWarning(ShortcutAction action, ShortcutAction bumped) {
        shortcutConflictWarningLabel.setText(
                "\"" + action.displayLabel() + "\" now uses that shortcut — \"" + bumped.displayLabel() + "\" has been unbound.");
        shortcutConflictWarningLabel.setVisible(true);
        shortcutConflictWarningLabel.setManaged(true);

        HBox bumpedRow = shortcutRows.get(bumped);
        bumpedRow.getStyleClass()
                 .add(CssClasses.SHORTCUT_ROW_HIGHLIGHT);

        PauseTransition pause = new PauseTransition(Duration.seconds(4));
        pause.setOnFinished(e -> {
            shortcutConflictWarningLabel.setVisible(false);
            shortcutConflictWarningLabel.setManaged(false);
            bumpedRow.getStyleClass()
                     .remove(CssClasses.SHORTCUT_ROW_HIGHLIGHT);
        });
        pause.play();
    }
}
