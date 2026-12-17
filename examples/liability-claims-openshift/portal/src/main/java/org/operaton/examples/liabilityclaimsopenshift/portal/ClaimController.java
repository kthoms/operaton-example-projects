package org.operaton.examples.liabilityclaimsopenshift.portal;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/** The policyholder UI. A policyholder only ever reaches their own claims; others are answered with 404. */
@Controller
class ClaimController {

    private final ClaimService claims;

    ClaimController(ClaimService claims) {
        this.claims = claims;
    }

    @GetMapping("/")
    String home() {
        return "redirect:/claims";
    }

    @GetMapping("/claims")
    String list(@AuthenticationPrincipal OidcUser user, Model model) {
        model.addAttribute("user", displayName(user));
        model.addAttribute("claims", claims.claimsOf(username(user)));
        return "claims";
    }

    @GetMapping("/claims/new")
    String newClaim(@AuthenticationPrincipal OidcUser user, Model model) {
        form(user, model);
        return "claim-form";
    }

    @PostMapping("/claims")
    String report(@AuthenticationPrincipal OidcUser user, Model model, HttpServletResponse response,
                  RedirectAttributes redirect,
                  @RequestParam(defaultValue = "") String policyNumber,
                  @RequestParam(defaultValue = "") String incidentDate,
                  @RequestParam(defaultValue = "") String claimDescription,
                  @RequestParam(defaultValue = "") String statedAmount,
                  @RequestParam(name = "documents", required = false) List<MultipartFile> documents) {
        try {
            Claim claim = claims.report(username(user), policyNumber, incidentDate, claimDescription, statedAmount,
                documents);
            redirect.addFlashAttribute("notice", "Ihre Schadenmeldung wurde übermittelt. Ihre Schadennummer lautet "
                + claim.claimNumber() + ".");
            return "redirect:/claims/" + claim.claimNumber();
        } catch (ClaimService.Rejected e) {
            response.setStatus(e.status().value());
            form(user, model);
            model.addAttribute("errors", e.messages());
            model.addAttribute("policyNumber", policyNumber);
            model.addAttribute("incidentDate", incidentDate);
            model.addAttribute("claimDescription", claimDescription);
            model.addAttribute("statedAmount", statedAmount);
            return "claim-form";
        }
    }

    @GetMapping("/claims/{claimNumber}")
    String show(@AuthenticationPrincipal OidcUser user, @PathVariable String claimNumber, Model model) {
        detail(user, claimNumber, model);
        return "claim";
    }

    @PostMapping("/claims/{claimNumber}/documents")
    String upload(@AuthenticationPrincipal OidcUser user, @PathVariable String claimNumber, Model model,
                  HttpServletResponse response, RedirectAttributes redirect,
                  @RequestParam(name = "documents", required = false) List<MultipartFile> documents) {
        Claim claim = own(user, claimNumber);
        try {
            claims.upload(claim, documents);
            redirect.addFlashAttribute("notice", "Vielen Dank, Ihre Unterlagen sind bei uns eingegangen.");
            return "redirect:/claims/" + claimNumber;
        } catch (ClaimService.Rejected e) {
            response.setStatus(e.status().value());
            detail(user, claimNumber, model);
            model.addAttribute("errors", e.messages());
            return "claim";
        }
    }

    /** Beyond the container's hard limit the request never reaches the controller methods. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    String tooLarge(HttpServletResponse response, Model model) {
        response.setStatus(HttpStatus.CONTENT_TOO_LARGE.value());
        model.addAttribute("status", HttpStatus.CONTENT_TOO_LARGE.value());
        model.addAttribute("message", "Die hochgeladenen Dateien sind zu groß. Pro Datei sind höchstens 10 MB erlaubt.");
        return "error";
    }

    private void form(OidcUser user, Model model) {
        model.addAttribute("user", displayName(user));
        model.addAttribute("policies", claims.policiesOf(username(user)));
    }

    private void detail(OidcUser user, String claimNumber, Model model) {
        Claim claim = own(user, claimNumber);
        model.addAttribute("user", displayName(user));
        model.addAttribute("claim", claim);
        model.addAttribute("documents", claims.documents(claimNumber));
        model.addAttribute("status", claims.status(claimNumber));
    }

    private Claim own(OidcUser user, String claimNumber) {
        return claims.ownClaim(claimNumber, username(user))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static String username(OidcUser user) {
        return user.getPreferredUsername();
    }

    private static String displayName(OidcUser user) {
        return user.getFullName() != null ? user.getFullName() : username(user);
    }
}
