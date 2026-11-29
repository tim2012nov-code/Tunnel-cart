package com.example.tunnelcart;

/** State the speed engine keeps for an ordinary minecart (implemented by the mixin). */
public interface TcCart {
    double tc$getSpeed();
    double tc$getDirX();
    double tc$getDirZ();
    void tc$set(double speed, double dirX, double dirZ);
}
