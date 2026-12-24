/** Clean JPMS application used to verify JSON-B provider discovery. */
module guiced.representations.jsonb.smoke {
    requires jakarta.json.bind;
    requires com.guicedee.jsonrepresentation;

    uses jakarta.json.bind.spi.JsonbProvider;

    // The provider binds these types reflectively.
    opens verification.jsonb;
}
