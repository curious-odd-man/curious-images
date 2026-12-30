package com.github.curiousoddman.curious_images.ui.controller.screen;

import com.github.curiousoddman.curious_images.persistence.MissingMediaRepository;
import com.github.curiousoddman.curious_images.domain.user.prefs.UserPreferencesService;
import com.github.curiousoddman.curious_images.util.async.jobs.JobManager;
import javafx.beans.binding.Bindings;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URL;
import java.util.List;
import java.util.ResourceBundle;

@Lazy
@Component
@RequiredArgsConstructor
public class ReScanLibraryController implements Initializable {
    private final JobManager             jobManager;
    private final MissingMediaRepository missingMediaRepository;
    private final UserPreferencesService userPreferencesService;

    @FXML
    public TextField path;
    @FXML
    public Button    scanButton;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        scanButton.disableProperty()
                  .bind(Bindings.createBooleanBinding(() -> !new File(path.getText()
                                                                          .trim()).isDirectory(),
                          path.textProperty()));
        path.setText(userPreferencesService.getLastLibraryFolder());
    }

    @FXML
    public void onChoosePath(ActionEvent actionEvent) {
        DirectoryChooser fileChooser = new DirectoryChooser();
        fileChooser.setTitle("Select library root directory");
        File current = new File(path.getText()
                                    .trim());
        if (current.isDirectory()) {
            fileChooser.setInitialDirectory(current.getAbsoluteFile());
        }
        File result = fileChooser.showDialog(((Node) actionEvent.getSource()).getScene()
                                                                             .getWindow());
        if (result != null) {
            path.setText(result.getAbsolutePath());
        }
    }

    @FXML
    public void onCancel() {
        ((Stage) path.getScene()
                     .getWindow()).close();
    }

    @FXML
    public void onRescan(ActionEvent actionEvent) {
        String folder = path.getText()
                            .trim();
        userPreferencesService.saveLastLibraryFolder(folder);
        missingMediaRepository.untrackByPath(folder);
        jobManager.submitImportJob(List.of(folder));
        ((Stage) path.getScene()
                     .getWindow()).close();
    }
}
