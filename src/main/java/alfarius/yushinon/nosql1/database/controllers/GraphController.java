package alfarius.yushinon.nosql1.database.controllers;

import alfarius.yushinon.nosql1.database.services.GraphProjectionService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import alfarius.yushinon.nosql1.database.repositories.UserRepository;

@RestController
@RequestMapping("/api/graph")
public class GraphController {
    private final GraphProjectionService graph;
    private final UserRepository users;

    public GraphController(GraphProjectionService graph, UserRepository users) {
        this.graph = graph;
        this.users = users;
    }

    @GetMapping("/common-neighbors")
    public Object common(@RequestParam long a, @RequestParam long b) {
        return graph.common(a, b);
    }

    @GetMapping("/data")
    public Object data() { return graph.graphData(); }

    @GetMapping("/similarity")
    public Map<String, Object> similarity(@RequestParam long a, @RequestParam long b) {
        return Map.of("a", a, "b", b, "jaccard", graph.similarity(a, b));
    }

    @GetMapping("/users/{id}/similar")
    public Object similar(@PathVariable long id, Authentication auth) {
        requireOwnerOrAdmin(id, auth);
        return graph.similar(id);
    }

    @GetMapping("/users/{id}/recommendations")
    public Object recommendations(@PathVariable long id, Authentication auth) {
        requireOwnerOrAdmin(id, auth);
        return graph.recommendations(id);
    }

    @PostMapping("/rebuild")
    public ResponseEntity<Void> rebuild() {
        graph.rebuild();
        return ResponseEntity.accepted().build();
    }

    private void requireOwnerOrAdmin(long id, Authentication auth) {
        if (auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) return;
        var user = users.findByUsername(auth.getName());
        if (user == null || !user.getId().equals(id)) throw new org.springframework.security.access.AccessDeniedException("Access denied");
    }
}
