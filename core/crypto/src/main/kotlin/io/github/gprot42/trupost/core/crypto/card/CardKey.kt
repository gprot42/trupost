package io.github.gprot42.trupost.core.crypto.card

import org.bouncycastle.openpgp.PGPPublicKeyRing

/**
 * A certificate whose secret keys live on a security key, together with the card to use them with. Made by
 * [io.github.gprot42.trupost.core.crypto.Pgp.cardKey] once the card is connected and its PIN checked.
 */
class CardKey internal constructor(
    internal val ring: PGPPublicKeyRing,
    internal val info: CardInfo,
    internal val card: OpenPgpCard,
)
