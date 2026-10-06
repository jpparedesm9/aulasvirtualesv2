package cloud.aulasvirtuales.lms.tenancy;

public interface TenantProvisioning {
    TenantRegistrationResult register(TenantRegistration registration);
    boolean isSlugAvailable(String slug);
}
