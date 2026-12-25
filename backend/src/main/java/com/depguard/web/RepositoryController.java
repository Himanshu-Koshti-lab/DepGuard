package com.depguard.web;

import com.depguard.repository.RepositoryCheck;
import com.depguard.repository.RepositorySetting;
import com.depguard.repository.RepositoryStore;
import com.depguard.repository.RepositoryStore.Edit;
import com.depguard.repository.RepositoryStore.View;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/repositories")
public class RepositoryController {

    public record TestResult(boolean ok, String message) {}

    private final RepositoryStore store;
    private final RepositoryCheck check;

    public RepositoryController(RepositoryStore store, RepositoryCheck check) {
        this.store = store;
        this.check = check;
    }

    @GetMapping
    public List<View> list() {
        return store.all();
    }

    /** Saves the whole list, in the order in which the repositories are searched. */
    @PutMapping
    public List<View> save(@RequestBody List<Edit> repositories) {
        return store.replace(repositories);
    }

    /** Tries one repository without saving it. */
    @PostMapping("/test")
    public TestResult test(@RequestBody Edit repository) {
        RepositorySetting setting = store.read(repository);
        RepositoryCheck.Status status = check.checkNow(setting);
        return new TestResult(status == RepositoryCheck.Status.OK, status.describe(setting));
    }
}
