plugins {
    alias(libs.plugins.mail.jvm.library)
}

dependencies {
    implementation(libs.bouncycastle.pg)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.util)
}
