package com.forge.api.team;

import com.forge.common.audit.Audited;
import com.forge.contracts.team.CreateTeamRequest;
import com.forge.contracts.team.TeamView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 团队编排接口：supervisor / pipeline 最小闭环。 */
@RestController
@RequestMapping("/api/v1/teams")
public class TeamController {

    private final TeamService teamService;

    public TeamController(TeamService teamService) {
        this.teamService = teamService;
    }

    @GetMapping
    public List<TeamView> list() {
        return teamService.list();
    }

    @PostMapping
    @Audited(action = "team.create", resourceType = "team")
    public ResponseEntity<TeamView> create(@Valid @RequestBody CreateTeamRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(teamService.create(request));
    }

    @GetMapping("/{teamId}")
    public TeamView detail(@PathVariable UUID teamId) {
        return teamService.detail(teamId);
    }
}
