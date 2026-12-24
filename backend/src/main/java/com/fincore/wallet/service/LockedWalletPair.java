package com.fincore.wallet.service;

import com.fincore.wallet.entity.Wallet;

public record LockedWalletPair(Wallet first, Wallet second) {
}
