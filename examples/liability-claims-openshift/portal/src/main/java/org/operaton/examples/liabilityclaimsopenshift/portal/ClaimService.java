package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Reporting claims and uploading documents. A claim and its documents are stored (one transaction) before the
 * process is started; if the engine cannot be reached, the claim is removed again so that nothing is left that
 * the case handlers will never see.
 */
@Service
class ClaimService {

    static final long MAX_DOCUMENT_BYTES = 10L * 1024 * 1024;

    private static final String ENGINE_DOWN =
        "Ihre Anfrage konnte derzeit nicht verarbeitet werden. Bitte versuchen Sie es später noch einmal.";

    /** A request that is refused with German messages for the policyholder; nothing was stored. */
    static class Rejected extends RuntimeException {
        private final HttpStatus status;
        private final List<String> messages;

        Rejected(HttpStatus status, String... messages) {
            this(status, List.of(messages));
        }

        Rejected(HttpStatus status, List<String> messages) {
            super(String.join(" ", messages));
            this.status = status;
            this.messages = messages;
        }

        HttpStatus status() {
            return status;
        }

        List<String> messages() {
            return messages;
        }
    }

    private record Upload(String fileName, String contentType, byte[] content) {
    }

    private final PortalRepository repository;
    private final EngineClient engine;
    private final PortalProperties properties;
    private final TransactionTemplate transaction;

    ClaimService(PortalRepository repository, EngineClient engine, PortalProperties properties,
                 TransactionTemplate transaction) {
        this.repository = repository;
        this.engine = engine;
        this.properties = properties;
        this.transaction = transaction;
    }

    List<Policy> policiesOf(String username) {
        return repository.policiesOf(username);
    }

    List<Claim> claimsOf(String username) {
        return repository.claimsOf(username);
    }

    /** The claim if it belongs to the user; a foreign claim is indistinguishable from an unknown one. */
    Optional<Claim> ownClaim(String claimNumber, String username) {
        return repository.claim(claimNumber).filter(claim -> claim.holderUsername().equals(username));
    }

    /** Any claim, for staff. */
    Optional<Claim> claim(String claimNumber) {
        return repository.claim(claimNumber);
    }

    List<ClaimDocument> documents(String claimNumber) {
        return repository.documents(claimNumber);
    }

    Optional<ClaimDocument> document(String claimNumber, long id) {
        return repository.document(claimNumber, id);
    }

    byte[] content(ClaimDocument document) {
        return repository.content(document.id());
    }

    /** The status from the engine's history; a message instead of the status when the engine is unreachable. */
    EngineClient.ClaimStatus status(String claimNumber) {
        try {
            return engine.status(claimNumber);
        } catch (EngineClient.EngineException e) {
            return new EngineClient.ClaimStatus("Der Bearbeitungsstand ist derzeit nicht abrufbar.", false);
        }
    }

    Claim report(String username, String policyNumber, String incidentDate, String description, String statedAmount,
                 List<MultipartFile> files) {
        List<String> errors = new ArrayList<>();
        Policy policy = repository.policy(policyNumber).filter(p -> p.holderUsername().equals(username)).orElse(null);
        if (policy == null) {
            errors.add("Bitte wählen Sie eine Ihrer Policen aus.");
        }
        LocalDate date = parseDate(incidentDate, errors);
        if (description.isBlank()) {
            errors.add("Bitte beschreiben Sie den Schaden.");
        } else if (description.length() > 4000) {
            errors.add("Die Beschreibung darf höchstens 4000 Zeichen lang sein.");
        }
        long amount = parseAmount(statedAmount, errors);
        List<Upload> uploads = accept(files, errors);
        if (!errors.isEmpty()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, errors);
        }

        Claim claim = transaction.execute(tx -> {
            Claim stored = new Claim(repository.nextClaimNumber(), policy.policyNumber(), username, date,
                description.strip(), amount, null);
            repository.insertClaim(stored);
            store(stored.claimNumber(), uploads);
            return stored;
        });
        try {
            engine.startClaim(new EngineClient.ClaimStart(claim.claimNumber(), policy.policyNumber(),
                policy.holderName(), policy.holderEmail(), date, claim.description(), amount,
                properties.baseUrl() + "/claims/" + claim.claimNumber()));
        } catch (EngineClient.EngineException e) {
            repository.deleteClaim(claim.claimNumber());
            throw new Rejected(HttpStatus.SERVICE_UNAVAILABLE, ENGINE_DOWN);
        }
        return claim;
    }

    /** Stores documents for a claim that waits for them and tells the engine. */
    void upload(Claim claim, List<MultipartFile> files) {
        EngineClient.ClaimStatus status;
        try {
            status = engine.status(claim.claimNumber());
        } catch (EngineClient.EngineException e) {
            throw new Rejected(HttpStatus.SERVICE_UNAVAILABLE, ENGINE_DOWN);
        }
        if (!status.waitingForDocuments()) {
            throw new Rejected(HttpStatus.CONFLICT, "Zu diesem Schaden wurden derzeit keine Unterlagen angefordert. "
                + "Sollten wir Unterlagen benötigen, melden wir uns bei Ihnen.");
        }
        List<String> errors = new ArrayList<>();
        List<Upload> uploads = accept(files, errors);
        if (errors.isEmpty() && uploads.isEmpty()) {
            errors.add("Bitte wählen Sie mindestens eine Datei aus.");
        }
        if (!errors.isEmpty()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, errors);
        }
        List<Long> ids = transaction.execute(tx -> store(claim.claimNumber(), uploads));
        try {
            engine.correlateDocumentsUploaded(claim.claimNumber());
        } catch (EngineClient.EngineException e) {
            repository.deleteDocuments(ids);
            throw new Rejected(HttpStatus.SERVICE_UNAVAILABLE, ENGINE_DOWN);
        }
    }

    private List<Long> store(String claimNumber, List<Upload> uploads) {
        List<Long> ids = new ArrayList<>();
        for (Upload upload : uploads) {
            ids.add(repository.insertDocument(claimNumber, upload.fileName(), upload.contentType(), upload.content()));
        }
        return ids;
    }

    private static LocalDate parseDate(String value, List<String> errors) {
        try {
            LocalDate date = LocalDate.parse(value.strip());
            if (date.isAfter(LocalDate.now())) {
                errors.add("Das Schadendatum darf nicht in der Zukunft liegen.");
            }
            return date;
        } catch (DateTimeParseException e) {
            errors.add("Bitte geben Sie das Schadendatum an.");
            return null;
        }
    }

    private static long parseAmount(String value, List<String> errors) {
        if (value.strip().matches("\\d{1,9}")) {
            return Long.parseLong(value.strip());
        }
        errors.add("Bitte geben Sie die Schadenhöhe in ganzen Euro an (nur Ziffern).");
        return 0;
    }

    /** Checks every selected file (type by content, not by name or declared type; size); collects the messages. */
    private static List<Upload> accept(List<MultipartFile> files, List<String> errors) {
        List<Upload> uploads = new ArrayList<>();
        for (MultipartFile file : files == null ? List.<MultipartFile>of() : files) {
            String name = fileName(file);
            if (name.isEmpty() && file.isEmpty()) {
                continue; // no file selected in the form
            }
            if (file.getSize() > MAX_DOCUMENT_BYTES) {
                errors.add("„" + name + "“ ist größer als 10 MB.");
                continue;
            }
            byte[] content;
            try {
                content = file.getBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (content.length == 0) {
                errors.add("„" + name + "“ ist leer.");
                continue;
            }
            String type = sniff(content);
            if (type == null || !type.equals(file.getContentType())) {
                errors.add("„" + name + "“: Dateityp nicht erlaubt. Zulässig sind JPEG, PNG und PDF.");
                continue;
            }
            uploads.add(new Upload(name, type, content));
        }
        return uploads;
    }

    private static String fileName(MultipartFile file) {
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).strip();
        return name.length() > 255 ? name.substring(0, 255) : name;
    }

    /** The allowed content type by magic bytes, or null. */
    private static String sniff(byte[] content) {
        if (startsWith(content, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(content, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (startsWith(content, '%', 'P', 'D', 'F', '-')) {
            return "application/pdf";
        }
        return null;
    }

    private static boolean startsWith(byte[] content, int... magic) {
        if (content.length < magic.length) {
            return false;
        }
        byte[] expected = new byte[magic.length];
        for (int i = 0; i < magic.length; i++) {
            expected[i] = (byte) magic[i];
        }
        return Arrays.equals(Arrays.copyOf(content, magic.length), expected);
    }
}
