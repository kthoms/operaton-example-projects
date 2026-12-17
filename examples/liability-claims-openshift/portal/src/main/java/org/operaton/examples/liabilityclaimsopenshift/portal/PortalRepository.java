package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.Year;
import java.util.List;
import java.util.Optional;

/** All SQL of the portal (schema {@code portal}, migrated by Flyway). */
@Repository
class PortalRepository {

    /** One payment per claim. */
    record Payment(String claimNumber, long amount, OffsetDateTime paidAt) {
    }

    private final JdbcClient jdbc;

    PortalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Policy> policy(String policyNumber) {
        return jdbc.sql("select * from policy where policy_number = ?").param(policyNumber).query(Policy.class).optional();
    }

    List<Policy> policiesOf(String username) {
        return jdbc.sql("select * from policy where holder_username = ? order by policy_number")
            .param(username).query(Policy.class).list();
    }

    String nextClaimNumber() {
        long sequence = jdbc.sql("select nextval('claim_number_seq')").query(Long.class).single();
        return "CLM-%d-%06d".formatted(Year.now().getValue(), sequence);
    }

    void insertClaim(Claim claim) {
        jdbc.sql("""
            insert into claim (claim_number, policy_number, holder_username, incident_date, description, stated_amount)
            values (?, ?, ?, ?, ?, ?)""")
            .params(claim.claimNumber(), claim.policyNumber(), claim.holderUsername(), claim.incidentDate(),
                claim.description(), claim.statedAmount())
            .update();
    }

    Optional<Claim> claim(String claimNumber) {
        return jdbc.sql("select * from claim where claim_number = ?").param(claimNumber).query(Claim.class).optional();
    }

    List<Claim> claimsOf(String username) {
        return jdbc.sql("select * from claim where holder_username = ? order by created_at desc, claim_number desc")
            .param(username).query(Claim.class).list();
    }

    void deleteClaim(String claimNumber) {
        jdbc.sql("delete from claim where claim_number = ?").param(claimNumber).update(); // documents cascade
    }

    long insertDocument(String claimNumber, String fileName, String contentType, byte[] content) {
        return jdbc.sql("""
            insert into claim_document (claim_number, file_name, content_type, size, content)
            values (?, ?, ?, ?, ?) returning id""")
            .params(claimNumber, fileName, contentType, content.length, content).query(Long.class).single();
    }

    void deleteDocuments(List<Long> ids) {
        for (long id : ids) {
            jdbc.sql("delete from claim_document where id = ?").param(id).update();
        }
    }

    List<ClaimDocument> documents(String claimNumber) {
        return jdbc.sql("select id, file_name, content_type, size from claim_document where claim_number = ? order by id")
            .param(claimNumber).query(ClaimDocument.class).list();
    }

    Optional<ClaimDocument> document(String claimNumber, long id) {
        return jdbc.sql("select id, file_name, content_type, size from claim_document where claim_number = ? and id = ?")
            .params(claimNumber, id).query(ClaimDocument.class).optional();
    }

    byte[] content(long documentId) {
        return jdbc.sql("select content from claim_document where id = ?").param(documentId).query(byte[].class).single();
    }

    /** Records the payment unless the claim has one already; true when this call created it. */
    boolean insertPayment(String claimNumber, long amount) {
        return jdbc.sql("insert into payment (claim_number, amount) values (?, ?) on conflict (claim_number) do nothing")
            .params(claimNumber, amount).update() == 1;
    }

    Payment payment(String claimNumber) {
        return jdbc.sql("select claim_number, amount, paid_at from payment where claim_number = ?")
            .param(claimNumber).query(Payment.class).single();
    }
}
