package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * The API of the workers (header {@code X-Internal-Token}, see {@link SecurityConfig}): policies, the documents
 * of a claim (never process variables) and the payment record, idempotent per claim.
 */
@RestController
@RequestMapping("/internal")
class InternalApiController {

    record PaymentRequest(Long amount) {
    }

    private final PortalRepository repository;

    InternalApiController(PortalRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/policies/{policyNumber}")
    Policy policy(@PathVariable String policyNumber) {
        return repository.policy(policyNumber).orElseThrow(notFound());
    }

    @GetMapping("/claims/{claimNumber}/documents")
    List<ClaimDocument> documents(@PathVariable String claimNumber) {
        claim(claimNumber);
        return repository.documents(claimNumber);
    }

    @GetMapping("/claims/{claimNumber}/documents/{id}")
    ResponseEntity<byte[]> document(@PathVariable String claimNumber, @PathVariable long id) {
        ClaimDocument document = repository.document(claimNumber, id).orElseThrow(notFound());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(document.contentType()))
            .body(repository.content(document.id()));
    }

    /** 201 for the payment this call recorded, 200 with the existing one when the claim was paid before. */
    @PostMapping("/claims/{claimNumber}/payments")
    ResponseEntity<PortalRepository.Payment> pay(@PathVariable String claimNumber, @RequestBody PaymentRequest request) {
        claim(claimNumber);
        if (request.amount() == null || request.amount() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be a whole number of euros");
        }
        boolean created = repository.insertPayment(claimNumber, request.amount());
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.OK).body(repository.payment(claimNumber));
    }

    private void claim(String claimNumber) {
        repository.claim(claimNumber).orElseThrow(notFound());
    }

    private static java.util.function.Supplier<ResponseStatusException> notFound() {
        return () -> new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
