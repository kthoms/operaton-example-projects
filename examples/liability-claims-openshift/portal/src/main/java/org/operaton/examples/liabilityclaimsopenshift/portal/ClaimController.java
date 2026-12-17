package org.operaton.examples.liabilityclaimsopenshift.portal;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The policyholder UI. A policyholder only ever reaches their own claims; others are answered with 404. Staff
 * (role {@code staff}, see {@link SecurityConfig}) read any claim page and download its documents: the link of their
 * task forms.
 */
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
    String show(@AuthenticationPrincipal OidcUser user, Authentication authentication, @PathVariable String claimNumber,
                Model model) {
        detail(user, visible(user, authentication, claimNumber), isStaff(authentication), model);
        return "claim";
    }

    /** The document as a download (never shown inline), under its stored name with everything unusual replaced. */
    @GetMapping("/claims/{claimNumber}/documents/{id}")
    ResponseEntity<byte[]> document(@AuthenticationPrincipal OidcUser user, Authentication authentication,
                                    @PathVariable String claimNumber, @PathVariable long id) {
        Claim claim = visible(user, authentication, claimNumber);
        ClaimDocument document = claims.document(claim.claimNumber(), id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(document.contentType()))
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(downloadName(document), StandardCharsets.UTF_8).build().toString())
            .body(claims.content(document));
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
            detail(user, claim, false, model);
            model.addAttribute("errors", e.messages());
            return "claim";
        }
    }

    private void form(OidcUser user, Model model) {
        model.addAttribute("user", displayName(user));
        model.addAttribute("policies", claims.policiesOf(username(user)));
    }

    private void detail(OidcUser user, Claim claim, boolean staff, Model model) {
        model.addAttribute("user", displayName(user));
        model.addAttribute("claim", claim);
        model.addAttribute("staff", staff);
        model.addAttribute("documents", claims.documents(claim.claimNumber()));
        model.addAttribute("status", claims.status(claim.claimNumber()));
    }

    private Claim own(OidcUser user, String claimNumber) {
        return claims.ownClaim(claimNumber, username(user))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** Any claim for staff, the own claims for a policyholder. */
    private Claim visible(OidcUser user, Authentication authentication, String claimNumber) {
        if (isStaff(authentication)) {
            return claims.claim(claimNumber).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        }
        return own(user, claimNumber);
    }

    /** From the authentication, which carries the mapped roles (the OIDC principal keeps Keycloak's own). */
    private static boolean isStaff(Authentication authentication) {
        return authentication.getAuthorities().stream()
            .anyMatch(authority -> ("ROLE_" + SecurityConfig.STAFF_ROLE).equals(authority.getAuthority()));
    }

    /** Letters, digits, dot, dash, underscore and space survive; everything else (quotes, control characters) is "_". */
    static String downloadName(ClaimDocument document) {
        String name = document.fileName().replaceAll("[^\\p{L}\\p{N}._ -]", "_").strip();
        return name.isEmpty() ? "dokument-" + document.id() : name;
    }

    private static String username(OidcUser user) {
        return user.getPreferredUsername();
    }

    private static String displayName(OidcUser user) {
        return user.getFullName() != null ? user.getFullName() : username(user);
    }
}
