package org.openhab.binding.idsmyrv.internal.config;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Configuration for an IDS MyRV Light Thing.
 * Extends {@link DeviceConfiguration} to inherit stable identity fields.
 *
 * @author Simon Ulbrich - Initial contribution
 */
@NonNullByDefault
public class LightConfiguration extends DeviceConfiguration {

    @Override
    public boolean isValid() {
        return address > 0 && address < 256;
    }
}
