package com.rateguard.ratelimitconfig.web;

import com.rateguard.ratelimitconfig.domain.PlanRepository;
import com.rateguard.ratelimitconfig.domain.SubscriptionPlan;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The subscription plan catalogue (BASIC / PREMIUM / ENTERPRISE). Limits themselves live in the policies. */
@RestController
@RequestMapping("/admin/plans")
public class AdminPlanController {

    public record PlanDto(String code, String displayName, String description, boolean enabled) {
        static PlanDto from(SubscriptionPlan p) {
            return new PlanDto(p.getCode(), p.getDisplayName(), p.getDescription(), p.isEnabled());
        }
    }

    public record PlanUpdate(@NotBlank @Size(max = 64) String displayName, @Size(max = 255) String description, boolean enabled) {
    }

    private final PlanRepository plans;

    public AdminPlanController(PlanRepository plans) {
        this.plans = plans;
    }

    @GetMapping
    public List<PlanDto> list() {
        return plans.findAll().stream().map(PlanDto::from).toList();
    }

    @PutMapping("/{code}")
    @Transactional
    public PlanDto update(@PathVariable String code, @Valid @RequestBody PlanUpdate update) {
        SubscriptionPlan plan = plans.findById(code).orElseThrow(() -> new NoSuchElementException("plan " + code));
        plan.update(update.displayName(), update.description(), update.enabled());
        return PlanDto.from(plan);
    }
}
