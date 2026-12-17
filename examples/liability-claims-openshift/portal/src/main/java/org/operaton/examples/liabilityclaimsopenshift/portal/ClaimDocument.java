package org.operaton.examples.liabilityclaimsopenshift.portal;

/** The metadata of a stored document; the content is read separately. Serialized as the internal API's list entry. */
record ClaimDocument(long id, String fileName, String contentType, long size) {
}
