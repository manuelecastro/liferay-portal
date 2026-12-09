/**
 * SPDX-FileCopyrightText: (c) 2026 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.portal.security.fips.internal.security.pwd;

import com.liferay.petra.string.StringPool;
import com.liferay.portal.kernel.dao.orm.ActionableDynamicQuery;
import com.liferay.portal.kernel.dao.orm.DynamicQuery;
import com.liferay.portal.kernel.dao.orm.OrderFactoryUtil;
import com.liferay.portal.kernel.dao.orm.RestrictionsFactoryUtil;
import com.liferay.portal.kernel.exception.PortalException;
import com.liferay.portal.kernel.model.PasswordTracker;
import com.liferay.portal.kernel.model.User;
import com.liferay.portal.kernel.model.UserConstants;
import com.liferay.portal.kernel.security.fips.FIPSAuditEvent;
import com.liferay.portal.kernel.security.fips.FIPSAuditUtil;
import com.liferay.portal.kernel.security.fips.FIPSModeValidator;
import com.liferay.portal.kernel.security.pwd.PasswordEncryptor;
import com.liferay.portal.kernel.service.PasswordTrackerLocalService;
import com.liferay.portal.kernel.service.UserLocalService;
import com.liferay.portal.kernel.transaction.Propagation;
import com.liferay.portal.kernel.transaction.TransactionConfig;
import com.liferay.portal.kernel.transaction.TransactionInvokerUtil;
import com.liferay.portal.kernel.util.PwdGenerator;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * @author Manuele Castro
 */
public class PlaintextPasswordHasher {

	public PlaintextPasswordHasher(
		PasswordTrackerLocalService passwordTrackerLocalService,
		UserLocalService userLocalService) {

		_passwordTrackerLocalService = passwordTrackerLocalService;
		_userLocalService = userLocalService;
	}

	public void hashPlaintextPasswords(long companyId) throws Throwable {
		long deletedPasswordTrackersCount = TransactionInvokerUtil.invoke(
			_transactionConfig, () -> _deletePasswordTrackers(companyId));

		AtomicLong hashedPasswordsCount = new AtomicLong();
		AtomicLong replacedPasswordsCount = new AtomicLong();

		long lastUserId = 0;

		while (true) {
			long previousUserId = lastUserId;

			lastUserId = TransactionInvokerUtil.invoke(
				_transactionConfig,
				() -> _hashPlaintextPasswords(
					companyId, hashedPasswordsCount, previousUserId,
					replacedPasswordsCount));

			if (lastUserId == previousUserId) {
				break;
			}
		}

		if ((deletedPasswordTrackersCount == 0) &&
			(hashedPasswordsCount.get() == 0) &&
			(replacedPasswordsCount.get() == 0)) {

			return;
		}

		FIPSAuditEvent fipsAuditEvent = new FIPSAuditEvent(
			"plaintext-passwords-hashed", FIPSAuditEvent.Severity.INFO);

		fipsAuditEvent.put("company-id", companyId);
		fipsAuditEvent.put(
			"deleted-password-trackers-count", deletedPasswordTrackersCount);
		fipsAuditEvent.put(
			"hashed-passwords-count", hashedPasswordsCount.get());
		fipsAuditEvent.put(
			"replaced-passwords-count", replacedPasswordsCount.get());

		FIPSAuditUtil.write(fipsAuditEvent);
	}

	private long _deletePasswordTrackers(long companyId)
		throws PortalException {

		ActionableDynamicQuery actionableDynamicQuery =
			_passwordTrackerLocalService.getActionableDynamicQuery();

		actionableDynamicQuery.setAddCriteriaMethod(
			dynamicQuery -> dynamicQuery.add(
				RestrictionsFactoryUtil.like(
					"password", _PASSWORD_PREFIX_NONE + StringPool.PERCENT)));
		actionableDynamicQuery.setCompanyId(companyId);
		actionableDynamicQuery.setPerformActionMethod(
			(PasswordTracker passwordTracker) ->
				_passwordTrackerLocalService.deletePasswordTracker(
					passwordTracker));

		long passwordTrackersCount = actionableDynamicQuery.performCount();

		actionableDynamicQuery.performActions();

		return passwordTrackersCount;
	}

	private long _hashPlaintextPasswords(
			long companyId, AtomicLong hashedPasswordsCount,
			long previousUserId, AtomicLong replacedPasswordsCount)
		throws PortalException {

		DynamicQuery dynamicQuery = _userLocalService.dynamicQuery();

		dynamicQuery.add(RestrictionsFactoryUtil.eq("companyId", companyId));
		dynamicQuery.add(RestrictionsFactoryUtil.isNotNull("password"));
		dynamicQuery.add(
			RestrictionsFactoryUtil.or(
				RestrictionsFactoryUtil.eq("passwordEncrypted", false),
				RestrictionsFactoryUtil.like(
					"password", _PASSWORD_PREFIX_NONE + StringPool.PERCENT)));
		dynamicQuery.add(
			RestrictionsFactoryUtil.ne("type", UserConstants.TYPE_GUEST));
		dynamicQuery.add(RestrictionsFactoryUtil.gt("userId", previousUserId));
		dynamicQuery.addOrder(OrderFactoryUtil.asc("userId"));

		List<User> users = _userLocalService.dynamicQuery(
			dynamicQuery, 0, _BATCH_SIZE);

		if (users.isEmpty()) {
			return previousUserId;
		}

		for (User user : users) {
			String password = user.getPassword();

			if (user.isPasswordEncrypted()) {
				password = password.substring(_PASSWORD_PREFIX_NONE.length());
			}

			if (FIPSModeValidator.isNotAllowedPassword(password)) {
				password = PwdGenerator.getPassword(20);

				replacedPasswordsCount.incrementAndGet();
			}
			else {
				hashedPasswordsCount.incrementAndGet();
			}

			_userLocalService.updatePassword(
				user.getUserId(), password, password, user.isPasswordReset(),
				true);
		}

		User user = users.get(users.size() - 1);

		return user.getUserId();
	}

	private static final int _BATCH_SIZE = 100;

	private static final String _PASSWORD_PREFIX_NONE =
		"{" + PasswordEncryptor.TYPE_NONE + "}";

	private static final TransactionConfig _transactionConfig =
		TransactionConfig.Factory.create(
			Propagation.REQUIRED, new Class<?>[] {Exception.class});

	private final PasswordTrackerLocalService _passwordTrackerLocalService;
	private final UserLocalService _userLocalService;

}