package org.operaton.examples.liabilityclaimsopenshift.portal;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** A reported claim; {@code statedAmount} is in whole euros. */
record Claim(String claimNumber, String policyNumber, String holderUsername, LocalDate incidentDate,
             String description, long statedAmount, OffsetDateTime createdAt) {
}
