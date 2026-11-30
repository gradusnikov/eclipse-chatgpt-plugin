package com.github.gradusnikov.eclipse.assistai.mcp.modern;

/**
 * The confirmation security cases against the modern-only {@code /mcp2/<server>}
 * endpoint.
 */
public class ModernConfirmationModernOnlyEndpointPDETest extends ModernConfirmationSecurityPDETestBase
{
    @Override
    protected boolean dualEndpoint()
    {
        return false;
    }
}
