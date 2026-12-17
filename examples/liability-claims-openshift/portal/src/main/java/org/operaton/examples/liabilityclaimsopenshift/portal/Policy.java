package org.operaton.examples.liabilityclaimsopenshift.portal;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** A private-liability policy; amounts are whole euros. Serialized as the internal API's policy. */
record Policy(String policyNumber, @JsonIgnore String holderUsername, String holderName, String holderEmail,
              boolean active, long coverageSum, long deductible) {
}
