package com.github.gradusnikov.eclipse.assistai.mcp.modern;

/**
 * The confirmation security cases against the dual-protocol {@code /mcp/<server>}
 * endpoint that clients are configured with.
 */
public class ModernConfirmationSharedEndpointPDETest extends ModernConfirmationSecurityPDETestBase
{
    @Override
    protected boolean dualEndpoint()
    {
        return true;
    }
}
