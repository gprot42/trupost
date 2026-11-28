plugins {
    alias(libs.plugins.mail.jvm.library)
    // SoftCard: a pretend OpenPGP security key, shared with other modules' tests.
    `java-test-fixtures`
}

dependencies {
    implementation(libs.bouncycastle.pg)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.util)
    testFixturesImplementation(libs.bouncycastle.pg)
    testFixturesImplementation(libs.bouncycastle.prov)
}
