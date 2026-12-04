// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Test helper only: a gateway module that looks at the Counter-Strike module's tag provider from
// outside, through the gateway's own tag manager, as a project would. /system/cstrike-tagcheck/...
package tagcheck;

import com.inductiveautomation.ignition.common.licensing.LicenseState;
import com.inductiveautomation.ignition.gateway.model.AbstractGatewayModuleHook;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;

public class GatewayHook extends AbstractGatewayModuleHook {
    static volatile GatewayContext context;

    @Override
    public void setup(GatewayContext ctx) {
        context = ctx;
    }

    @Override
    public void startup(LicenseState activationState) {
        context.getWebResourceManager().addServlet("cstrike-tagcheck", CheckServlet.class);
    }

    @Override
    public void shutdown() {
        context.getWebResourceManager().removeServlet("cstrike-tagcheck");
    }

    @Override
    public boolean isFreeModule() {
        return true;
    }
}
